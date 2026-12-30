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
package com.music.spotui.orpheon

import android.content.Context
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Downloads and installs an Orpheon extension from an address.
 *
 * The address may be a GitHub repository (`github.com/owner/repo`), which is how Orpheon's
 * "Install from an address" works: the newest release's `.zip` asset is used when there is one,
 * otherwise the release archive, otherwise the default branch's archive. A direct `.zip` address
 * is downloaded as it is.
 */
object OrpheonInstaller {

    /** Downloads and installs the package at [address]. Throws with a readable message on failure. */
    fun install(context: Context, address: String): OrpheonPackage {
        val trimmed = address.trim()
        require(trimmed.isNotBlank()) { "Enter an address" }
        val store = OrpheonPackageStore(context)
        val target = File(context.cacheDir, "orpheon-install.zip")
        // The shared client follows redirects, including between http and https, by default.
        val client: OkHttpClient = com.music.spotui.net.SharedHttp.base
        val github = parseGithub(trimmed)
        val gitlab = if (github == null) parseGitLab(trimmed) else null
        val codeberg = if (github == null && gitlab == null) parseCodeberg(trimmed) else null
        if (github != null) {
            val (owner, repo) = github
            val release = runCatching { latestReleaseUrl(client, owner, repo) }.getOrNull()
            if (release != null) {
                download(client, release, target)
            } else {
                val branches = listOf("main", "master")
                var downloaded = false
                for (branch in branches) {
                    val url = "https://github.com/$owner/$repo/archive/refs/heads/$branch.zip"
                    if (downloadIfOk(client, url, target)) {
                        downloaded = true
                        break
                    }
                }
                require(downloaded) { "No release or branch archive found for $owner/$repo" }
            }
        } else if (gitlab != null) {
            val (groupPath, repo) = gitlab
            var downloaded = false
            for (branch in listOf("main", "master")) {
                val url = "https://gitlab.com/$groupPath/$repo/-/archive/$branch/$repo-$branch.zip"
                if (downloadIfOk(client, url, target)) {
                    downloaded = true
                    break
                }
            }
            require(downloaded) { "No archive found on GitLab for $groupPath/$repo" }
        } else if (codeberg != null) {
            val (owner, repo) = codeberg
            var downloaded = false
            for (branch in listOf("main", "master")) {
                val url = "https://codeberg.org/$owner/$repo/archive/$branch.zip"
                if (downloadIfOk(client, url, target)) {
                    downloaded = true
                    break
                }
            }
            require(downloaded) { "No archive found on Codeberg for $owner/$repo" }
        } else {
            val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
            download(client, url, target)
        }
        return try {
            store.installZip(target, "address:$trimmed").getOrThrow()
        } finally {
            target.delete()
        }
    }

    private fun parseGithub(address: String): Pair<String, String>? {
        val match = Regex("github\\.com/([^/\\s]+)/([^/#?\\s]+)").find(address) ?: return null
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        return owner to repo
    }

    private fun parseGitLab(address: String): Pair<String, String>? {
        val match = Regex("gitlab\\.com/([^#?\\s]+)").find(address) ?: return null
        val path = match.groupValues[1].substringBefore("/-/").trim('/').removeSuffix(".git")
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return parts.dropLast(1).joinToString("/") to parts.last()
    }

    private fun parseCodeberg(address: String): Pair<String, String>? {
        val match = Regex("codeberg\\.org/([^/\\s]+)/([^/#?\\s]+)").find(address) ?: return null
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        return owner to repo
    }

    private fun latestReleaseUrl(client: OkHttpClient, owner: String, repo: String): String? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val json = JSONObject(response.body?.string().orEmpty())
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name")
                    if (!name.endsWith(".zip", true)) continue
                    val url = asset.optString("browser_download_url")
                    if (url.isNotBlank()) return url
                }
            }
            return json.optString("zipball_url").takeIf { it.isNotBlank() }
        }
    }

    private fun downloadIfOk(client: OkHttpClient, url: String, target: File): Boolean = runCatching {
        download(client, url, target)
        true
    }.getOrDefault(false)

    private fun download(client: OkHttpClient, url: String, target: File) {
        val request = Request.Builder().url(url).header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}").build()
        client.newCall(request).execute().use { response ->
            require(response.isSuccessful) { "The address answered HTTP ${response.code}" }
            val body = response.body ?: error("The address returned no file")
            val limit = 20L * 1024 * 1024
            var total = 0L
            target.outputStream().use { output ->
                val input = body.byteStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    require(total <= limit) { "The package is larger than 20 MB" }
                    output.write(buffer, 0, read)
                }
            }
        }
    }
}
