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
package com.music.spotui.plugin.host.binding

import com.music.spotui.plugin.api.v1.PluginStatus
import java.io.File

/**
 * Remembers whether each extension last reported itself as signed in, across app restarts.
 *
 * Some extensions keep their sign-in in their own storage keys (for example a session they
 * exchanged from the address that ended browser sign-in), so the host cannot tell from its
 * standard keys whether they are signed in. Before such an extension's process has started in
 * this app session there is no status to read either. This record holds the last answer each
 * extension gave, so the host neither skips a signed-in extension after a restart nor keeps
 * asking one that reported itself signed out.
 */
class SignInMemory(private val file: File?) {

    private val lock = Any()
    private var loaded = false
    private val states = mutableMapOf<String, Boolean>()

    /**
     * The sign-in state [pluginId] reported the last time it gave a status: true when signed in,
     * false when signed out, null when it has not reported one since this record began.
     */
    fun lastKnown(pluginId: String): Boolean? = synchronized(lock) {
        load()
        states[pluginId]
    }

    /**
     * Updates the record from the statuses currently known. Extensions missing from [statuses]
     * keep their record, because the host also drops a status only to read it again.
     */
    fun update(statuses: Map<String, PluginStatus>) {
        synchronized(lock) {
            load()
            var changed = false
            for ((id, status) in statuses) {
                if (states.put(id, status.authenticated) != status.authenticated) changed = true
            }
            if (changed) save()
        }
    }

    private fun load() {
        if (loaded) return
        val source = file?.takeIf { it.isFile }
        if (source == null) {
            loaded = true
            return
        }
        val lines = runCatching { source.readLines() }.getOrNull() ?: return
        loaded = true
        for (line in lines) {
            val id = line.substringBefore('\t').trim()
            val state = line.substringAfter('\t', "").trim()
            if (id.isNotEmpty() && (state == "1" || state == "0")) states[id] = state == "1"
        }
    }

    private fun save() {
        val target = file ?: return
        runCatching {
            target.parentFile?.mkdirs()
            val next = File.createTempFile(".state-", ".tmp", target.absoluteFile.parentFile)
            try {
                java.io.FileOutputStream(next).use {
                    it.write((states.toSortedMap().entries.joinToString("\n") { "${it.key}\t${if (it.value) 1 else 0}" }).toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                java.nio.file.Files.move(next.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                next.delete()
            }
        }
    }
}
