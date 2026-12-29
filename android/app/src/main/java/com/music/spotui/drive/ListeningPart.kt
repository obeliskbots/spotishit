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
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.preferences.listeningHistoryStore
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.stream.SettingsBackup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** The listening history changes with every song; it is saved at most this often. */
private val PAUSE_MS = TimeUnit.HOURS.toMillis(1)

/**
 * What the listener played, for Replay, the history and the smart cache, with small choices that
 * belong to single songs and playlists: a ZIP file with the app's own files.
 */
internal object ListeningPart : BackupPart("listening", "Listening history", "history", "listening.zip", pauseMs = PAUSE_MS) {
    /** The folders with a file for each month. */
    private val FOLDERS = listOf("listening", "listening-imported")
    private val FILES = listOf("listening-history.json", "youtube-matches.json", "video-offsets.json")

    /** The history of the smart cache; only its played songs are saved. */
    private const val SIGNALS = "cache-signals.bin"
    private const val CHOICES = "choices.json"
    private val CHOICE_FILES = arrayOf(
        "RecentItems", "spotishit_playlist_sort", "spotishit_liked_filter", "spotishit_kept_downloads", "spotishit_power",
        "spotishit_playcount", "spotishit_drive_lists", "spotishit_bedtime",
    )
    private val MONTH = Regex("\\d{4}-\\d{2}\\.json")

    /** The most bytes a file may have when it is unpacked. */
    private const val MOST_BYTES = 64 * 1024 * 1024

    private const val END_RECORD_BYTES = 22
    private val END_RECORD = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    private fun files(context: Context): List<Pair<String, File>> {
        // What was played last lies beside these files until they are written again.
        ListeningStats.writeWhole()
        listeningHistoryStore(context).writeWhole()
        val root = context.filesDir
        val months = FOLDERS.flatMap { folder ->
            File(root, folder).listFiles { file -> MONTH.matches(file.name) }.orEmpty().sorted().map { "$folder/${it.name}" to it }
        }
        return months + FILES.map { it to File(root, it) }.filter { (_, file) -> file.isFile }
    }

    override fun collect(context: Context): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, content: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
            for ((name, file) in files(context)) add(name, file.readBytes())
            add(SIGNALS, ListeningSignals.played())
            add(CHOICES, SettingsBackup.pack(context, *CHOICE_FILES).toString().toByteArray())
        }
        return out.toByteArray()
    }

    /** The times of the files: reading months of listening each time the app is left would cost more. */
    override fun fingerprint(context: Context): String =
        digest((files(context).joinToString { (name, file) -> "$name ${file.length()} ${file.lastModified()}" } +
            SettingsBackup.pack(context, *CHOICE_FILES)).toByteArray())

    /** The files take their places when the app starts next, because it keeps them in memory while it runs. */
    override fun restore(context: Context, saved: ByteArray) {
        // A file that was cut off can look finished to the reader, and the shorter history would then
        // replace the whole one in Drive.
        check(endsWhole(saved)) { "the file is cut off" }
        val folder = DriveRestore.listening(context)
        folder.deleteRecursively()
        ZipInputStream(ByteArrayInputStream(saved)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!known(entry.name)) continue
                val content = zip.readBytes().also { check(it.size <= MOST_BYTES) }
                File(folder, entry.name).apply { parentFile?.mkdirs() }.writeBytes(content)
            }
        }
    }

    /** Whether [zip] ends with the record every ZIP file ends with. [collect] writes no comment behind it. */
    private fun endsWhole(zip: ByteArray): Boolean {
        val at = zip.size - END_RECORD_BYTES
        return at >= 0 && END_RECORD.indices.all { zip[at + it] == END_RECORD[it] }
    }

    /** Whether [name] is one that [collect] writes, so nothing else of a changed file gets a place. */
    private fun known(name: String): Boolean =
        name in FILES || name == SIGNALS || name == CHOICES ||
            (name.substringBeforeLast('/') in FOLDERS && MONTH.matches(name.substringAfterLast('/')))

    /** Moves what [restore] unpacked into [folder] to its places. */
    fun take(context: Context, folder: File) {
        for (file in folder.walk().filter { it.isFile }.toList()) {
            val name = file.relativeTo(folder).invariantSeparatorsPath
            if (name == CHOICES) {
                SettingsBackup.unpack(context, JSONObject(file.readText()), *CHOICE_FILES)
                // Another try must not undo what the listener chose since.
                file.delete()
                continue
            }
            // Songs played since the app was installed again are less than what is restored; where
            // the phone holds more, it keeps its own.
            val target = File(context.filesDir, name)
            if (target.length() >= file.length()) continue
            target.parentFile?.mkdirs()
            // Written beside its place first, so a full phone keeps the file it has.
            val part = File(target.path + ".restored")
            try {
                file.copyTo(part, overwrite = true)
                if (!part.renameTo(target)) throw IOException("${file.name} could not be put in its place")
            } finally {
                part.delete()
            }
        }
    }
}
