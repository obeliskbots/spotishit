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
import android.os.Build
import android.provider.Settings
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * One file of a phone's backup. [kind] marks it in Drive, and [file] ends its name there. The pages
 * call it [title] and show the line icon [icon]. A [hidden] one lies in the part of the account
 * that only the app can read, so that sharing the folder "Spotishit" never shares it. A part that
 * changes all the time is saved again after [pauseMs].
 */
internal abstract class BackupPart(
    val kind: String,
    val title: String,
    val icon: String,
    val file: String,
    val hidden: Boolean = false,
    val pauseMs: Long = 0L,
) {
    abstract fun collect(context: Context): ByteArray

    /** A text that changes with the content; a part that is long to collect has a cheaper one. */
    open fun fingerprint(context: Context): String = digest(collect(context))

    /** Whether the content is saved again: it was with [saved], [ageMs] ago, and has [fingerprint] now. */
    open fun due(saved: String, fingerprint: String, ageMs: Long): Boolean = fingerprint != saved && ageMs !in 0L until pauseMs

    /** Puts back what [collect] made. One that cannot be read changes nothing and throws. */
    abstract fun restore(context: Context, saved: ByteArray)
}

/**
 * The backup of the app in Google Drive, saved by itself whenever something changed. Each phone has
 * files of its own in the folder "Backups". When Drive is connected, the listener chooses whether
 * the phone goes on with what it has or takes the parts of another backup.
 */
internal object DriveBackup {
    private const val TAG = "SpotishitDrive"
    private const val DEVICE = "device"
    private const val MODEL = "model"
    private const val NAME = "phone"
    private const val LISTENER = "listener"
    private val PARTS = listOf(AppearancePart, SettingsPart, ExtensionsPart, PlaylistsPart, ListeningPart, KeysPart)

    /**
     * A backup in Drive: the phone it is of, by the name the listener knows, when it was saved, as
     * the service writes it, and its [files]. [listener] stands for the Spotify account the phone
     * was signed in with, and is empty when that is not known.
     */
    class Found(
        val device: String,
        val model: String,
        val name: String,
        val savedAt: String,
        val listener: String,
        val files: Map<BackupPart, DriveFile>,
    ) {
        val parts: Set<BackupPart> get() = files.keys
    }

    /** Every backup in Drive, newest first. */
    fun all(api: DriveApi): List<Found> = files(api).groupBy { it.marks[DEVICE].orEmpty() }.map { (device, own) ->
        fun mark(name: String) = own.firstNotNullOfOrNull { it.marks[name] }.orEmpty()
        Found(
            device = device,
            model = mark(MODEL),
            name = mark(NAME).ifEmpty { mark(MODEL) },
            savedAt = own.first().changedAt,
            listener = mark(LISTENER),
            files = PARTS.mapNotNull { part -> own.firstOrNull { it.marks[DriveApi.KIND] == part.kind }?.let { part to it } }.toMap(),
        )
    }

    /** The files of every backup in Drive, newest first. */
    private fun files(api: DriveApi): List<DriveFile> {
        val (hidden, shown) = PARTS.partition { it.hidden }
        return (api.list(shown.map { it.kind }, hidden = false) + api.list(hidden.map { it.kind }, hidden = true))
            .sortedByDescending { it.changedAt }
    }

    /** The backups of every other install, newest first. */
    fun others(context: Context, api: DriveApi): List<Found> {
        val own = DriveStore.device(context)
        return all(api).filter { it.device != own }
    }

    /**
     * The one of [backups] that belongs on this phone, or null when the phone should go on with what
     * it has: because it was [used] already, or because every backup is of another Spotify account.
     * After the app was installed again, the backup of the same phone comes first.
     */
    fun suggested(backups: List<Found>, used: Boolean, listener: String, model: String = modelName()): Found? {
        if (used) return null
        val own = backups.filter { it.listener.isEmpty() || it.listener == listener }
        return own.firstOrNull { it.model == model } ?: own.firstOrNull()
    }

    /** Whether something changed since it was saved last. Never while a restored backup waits for the next start. */
    fun changed(context: Context): Boolean = !DriveRestore.waits(context) && PARTS.any { due(context, it) }

    private fun due(context: Context, part: BackupPart): Boolean {
        val saved = DriveStore.saved(context, part.kind)
        return part.due(saved.fingerprint, part.fingerprint(context), System.currentTimeMillis() - saved.at)
    }

    /**
     * Saves what changed on this phone in place of its earlier backup, or [everything]. A part that
     * was removed in Drive is saved again as well. One call waits for the other, because two at once
     * would each make files of their own. Blocking.
     */
    @Synchronized
    fun save(context: Context, api: DriveApi, everything: Boolean = false) {
        if (DriveRestore.waits(context)) return
        val folders = DriveFolders(api)
        val device = DriveStore.device(context)
        val name = phoneName(context)
        val marks = mapOf(DEVICE to device, MODEL to modelName(), NAME to name, LISTENER to DriveListener.mark(context)).filterValues(String::isNotEmpty)
        val own = files(api).filter { it.marks[DEVICE] == device }
        for (part in PARTS) {
            val earlier = own.firstOrNull { it.marks[DriveApi.KIND] == part.kind }
            if (!everything && earlier != null && !due(context, part)) continue
            val fingerprint = part.fingerprint(context)
            val label = DriveLabel(
                name = "${DriveSongFile.clean(name, "Phone")} ${part.file}",
                marks = marks + (DriveApi.KIND to part.kind),
                folder = if (part.hidden) DriveApi.HIDDEN else folders.backups,
            )
            val type = if (part.file.endsWith(".zip")) ZIP else DriveApi.JSON
            api.write(label, part.collect(context).toRequestBody(type), earlier)
            DriveStore.setSaved(context, part.kind, fingerprint)
        }
        val account = api.account()
        DriveStore.update(context) {
            it.copy(savedAt = System.currentTimeMillis(), used = account.used, limit = account.limit)
        }
    }

    /**
     * Puts the parts [wanted] of the backup [found] on this phone; the app has to start again
     * afterwards. With [goOn] later backups of this phone replace [found]: it is the same phone
     * before the app was installed again. They do not when a part could not be read, because the
     * backup is then the only place that holds it. Blocking.
     */
    fun restore(context: Context, api: DriveApi, found: Found, wanted: Set<BackupPart> = found.parts, goOn: Boolean = false) {
        val saved = found.files.filterKeys { it in wanted }.map { (part, file) -> part to api.read(file.id) }
        DriveRestore.clear(context)
        // A part that cannot be read is better left out than all of them.
        val refused = saved.mapNotNull { (part, content) ->
            runCatching { part.restore(context, content) }.exceptionOrNull()?.also { Log.w(TAG, "${part.kind} not restored: ${it.message}") }
        }
        if (saved.isNotEmpty() && refused.size == saved.size) throw refused.first()
        if (goOn && refused.isEmpty()) DriveStore.adoptDevice(context, found.device)
    }

    /** Whether [found] is of this phone model, so that it can be the same phone. */
    fun sameModel(found: Found): Boolean = found.model == modelName()

    /** Removes the backup [found] from Drive. Blocking. */
    fun remove(api: DriveApi, found: Found) = found.files.values.forEach { api.delete(it.id) }

    /** The name the listener gave the phone, which its maker sets to a readable one, or else its model. */
    fun phoneName(context: Context): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.trim()?.take(MOST_LETTERS)?.ifEmpty { null } ?: modelName()

    private fun modelName(): String {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar(Char::uppercase)
        val model = Build.MODEL.orEmpty()
        return (if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().ifEmpty { "Phone" }.take(MOST_LETTERS)
    }

    /** Drive refuses a mark that is longer than 124 bytes. */
    private const val MOST_LETTERS = 30
    private val ZIP = "application/zip".toMediaType()
}
