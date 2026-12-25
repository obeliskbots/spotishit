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

import android.util.Base64
import com.music.spotui.net.SharedHttp
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * A file or folder that Spotishit keeps in Google Drive. [marks] are the app's own properties of it,
 * [description] is the text the listener reads next to it and [folder] the folder it lies in.
 */
internal class DriveFile(
    val id: String,
    val name: String,
    val bytes: Long,
    val changedAt: String,
    val marks: Map<String, String>,
    val description: String,
    val folder: String,
)

/** What a file that is sent is called, where it goes and what is said about it. */
internal class DriveLabel(
    val name: String,
    val marks: Map<String, String>,
    val folder: String,
    val description: String = "",
    /** A JPEG picture that Drive shows for the file, or null. */
    val picture: ByteArray? = null,
)

/** The listener's Google account and how much of its storage is used; a [limit] of 0 means none. */
internal class DriveAccount(
    val name: String,
    val email: String,
    val photo: String,
    val used: Long,
    val limit: Long,
)

/** A request that Google Drive refused, or that could not be sent. */
internal class DriveException(val reason: Reason, message: String) : IOException(message) {
    enum class Reason {
        /** The access was withdrawn or has to be given again. */
        SIGNED_OUT,

        /** The storage of the account is full. */
        FULL,

        /** The file does not exist any more. */
        GONE,

        /** The service had too many requests. */
        BUSY,

        /** The service failed, which passes. */
        FAILING,
        OTHER,
    }
}

/**
 * Requests to the Google Drive service (version 3 of its public API) for the files that Spotishit
 * created itself. The access asked for covers nothing else in the account.
 *
 * Every call blocks and belongs on a background thread. [token] gives the access token for a
 * request; it is asked for a new one once when the service does not accept the first.
 */
internal class DriveApi(
    private val token: (renew: Boolean) -> String?,
    private val service: HttpUrl = SERVICE,
    client: OkHttpClient = SharedHttp.base,
) {
    private val http = client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Whether requests can be signed. False when the listener has to sign in again. */
    fun signedIn(): Boolean = token(false) != null

    /** The account the access belongs to, with its storage. */
    fun account(): DriveAccount {
        val url = path("drive/v3/about").addQueryParameter("fields", "user(displayName,emailAddress,photoLink),storageQuota(limit,usage)")
        val answer = json { url(url.build()) }
        val user = answer.optJSONObject("user") ?: JSONObject()
        val quota = answer.optJSONObject("storageQuota") ?: JSONObject()
        return DriveAccount(
            name = user.optString("displayName"),
            email = user.optString("emailAddress"),
            photo = user.optString("photoLink"),
            used = quota.optString("usage").toLongOrNull() ?: 0L,
            limit = quota.optString("limit").toLongOrNull() ?: 0L,
        )
    }

    /** All files marked as [kind]; [hidden] looks in the part of the account that only the app sees. */
    fun list(kind: String, hidden: Boolean = false): List<DriveFile> = list(listOf(kind), hidden)

    /** All files marked as one of [kinds]. */
    fun list(kinds: List<String>, hidden: Boolean): List<DriveFile> =
        find(kinds.joinToString(" or ", "(", ")") { marked(KIND, it) }, hidden)

    /** The files marked as [kind] whose mark [name] is [value]. */
    fun list(kind: String, name: String, value: String): List<DriveFile> =
        find("${marked(KIND, kind)} and ${marked(name, value)}", hidden = false)

    private fun marked(name: String, value: String) = "appProperties has { key='$name' and value='$value' }"

    /** All folders that the app made. */
    fun folders(): List<DriveFile> = find("mimeType = '$FOLDER'", hidden = false)

    private fun find(what: String, hidden: Boolean): List<DriveFile> {
        val found = ArrayList<DriveFile>()
        var next = ""
        do {
            val url = path("drive/v3/files")
                .addQueryParameter("q", "$what and trashed = false")
                .addQueryParameter("spaces", if (hidden) HIDDEN else "drive")
                .addQueryParameter("fields", "nextPageToken,files($FIELDS)")
                .addQueryParameter("pageSize", "1000")
            if (next.isNotEmpty()) url.addQueryParameter("pageToken", next)
            val answer = json { url(url.build()) }
            val files = answer.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) found += file(files.getJSONObject(i))
            next = answer.optString("nextPageToken")
        } while (next.isNotEmpty())
        return found
    }

    /** Makes a folder called [name] in [parent], or at the top of the account's Drive. [color] is `#rrggbb`. */
    fun createFolder(name: String, kind: String, parent: String? = null, color: String? = null): DriveFile {
        val about = JSONObject().put("name", name).put("mimeType", FOLDER)
            .put("appProperties", JSONObject().put(KIND, kind))
            .putOpt("folderColorRgb", color)
            .putOpt("parents", parent?.let { JSONArray().put(it) })
        val url = path("drive/v3/files").addQueryParameter("fields", FIELDS)
        return file(json { url(url.build()).post(about.toString().toRequestBody(JSON)) })
    }

    /** Writes the small file [label] with the content [body], in place of [earlier] when it is given. */
    fun write(label: DriveLabel, body: RequestBody, earlier: DriveFile? = null): DriveFile {
        val url = path("upload/drive/v3/files").apply { if (earlier != null) addPathSegment(earlier.id) }
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FIELDS)
        val about = describe(label)
        if (earlier != null) {
            // The folder of a file that exists is changed by the address, not by its description.
            about.remove("parents")
            if (earlier.folder != label.folder && label.folder != HIDDEN) {
                url.addQueryParameter("addParents", label.folder).addQueryParameter("removeParents", earlier.folder)
            }
        }
        val parts = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(about.toString().toRequestBody(JSON))
            .addPart(body)
            .build()
        return file(json { url(url.build()).method(if (earlier == null) "POST" else "PATCH", parts) })
    }

    /** Sends the large file [label], whose bytes [body] writes, in one piece. */
    fun send(label: DriveLabel, body: RequestBody): DriveFile {
        val url = path("upload/drive/v3/files")
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", FIELDS)
        val address = ask({
            url(url.build())
            header("X-Upload-Content-Type", body.contentType().toString())
            header("X-Upload-Content-Length", body.contentLength().toString())
            post(describe(label).toString().toRequestBody(JSON))
        }) { it.header("Location") } ?: throw DriveException(DriveException.Reason.OTHER, "No address for the upload")
        return file(json { url(address).put(body) })
    }

    /** Adds [marks] to those of the file [id]. */
    fun mark(id: String, marks: Map<String, String>): DriveFile {
        val url = path("drive/v3/files").addPathSegment(id).addQueryParameter("fields", FIELDS).build()
        val change = JSONObject().put("appProperties", JSONObject(marks))
        return file(json { url(url).patch(change.toString().toRequestBody(JSON)) })
    }

    /** The content of the small file [id]. */
    fun read(id: String): ByteArray = ask({ url(content(id)) }) { it.body.bytes() }

    /** Gives [take] the [length] bytes of the file [id] that begin at [from], piece by piece. */
    fun read(id: String, from: Long, length: Long, take: (ByteArray, Int) -> Unit) {
        val range = "bytes=$from-${from + length - 1}"
        ask({ url(content(id)).header("Range", range) }) { answer ->
            if (answer.code != 206 && from > 0L) throw DriveException(DriveException.Reason.OTHER, "The whole file came instead of $range")
            val source = answer.body.byteStream()
            val piece = ByteArray(PIECE)
            var left = length
            while (left > 0L) {
                val read = source.read(piece, 0, minOf(left, PIECE.toLong()).toInt())
                if (read < 0) throw IOException("The answer ended $left bytes early")
                take(piece, read)
                left -= read
            }
        }
    }

    /** Removes the file [id] for good. A file that is already gone counts as removed. */
    fun delete(id: String) {
        try {
            ask({ url(path("drive/v3/files").addPathSegment(id).build()).delete() }) {}
        } catch (error: DriveException) {
            if (error.reason != DriveException.Reason.GONE) throw error
        }
    }

    /** The address of the bytes of the file [id]. */
    fun content(id: String): HttpUrl =
        path("drive/v3/files").addPathSegment(id).addQueryParameter("alt", "media").build()

    private fun path(value: String): HttpUrl.Builder = service.newBuilder().addPathSegments(value)

    private fun json(request: Request.Builder.() -> Unit): JSONObject = ask(request) { JSONObject(it.body.string()) }

    /** Asks Drive, with a new token when it wants one, and again after a pause when it had too many requests. */
    private fun <T> ask(request: Request.Builder.() -> Unit, read: (Response) -> T): T {
        val pauses = PAUSES_MS.iterator()
        var renew = false
        while (true) {
            val access = token(renew) ?: break
            val call = http.newCall(Request.Builder().apply(request).header("Authorization", "Bearer $access").build())
            val refusal = call.execute().use { answer ->
                if (answer.isSuccessful) return read(answer)
                if (answer.code == 401) null else refusal(answer)
            }
            when {
                refusal == null -> if (renew) break else renew = true
                refusal.reason == DriveException.Reason.BUSY && pauses.hasNext() -> Thread.sleep(pauses.nextLong())
                else -> throw refusal
            }
        }
        throw DriveException(DriveException.Reason.SIGNED_OUT, "No access to Google Drive")
    }

    private fun refusal(answer: Response): DriveException {
        val text = runCatching { answer.body.string() }.getOrDefault("")
        val why = runCatching {
            JSONObject(text).getJSONObject("error").getJSONArray("errors").getJSONObject(0).getString("reason")
        }.getOrDefault("")
        val reason = when {
            answer.code == 404 -> DriveException.Reason.GONE
            why == "storageQuotaExceeded" -> DriveException.Reason.FULL
            why.contains("RateLimitExceeded", ignoreCase = true) || answer.code == 429 -> DriveException.Reason.BUSY
            answer.code >= 500 -> DriveException.Reason.FAILING
            why == "insufficientPermissions" || why == "appNotAuthorizedToFile" -> DriveException.Reason.SIGNED_OUT
            else -> DriveException.Reason.OTHER
        }
        return DriveException(reason, "Google Drive answered ${answer.code} $why")
    }

    companion object {
        /** The property that says what a file is, by which it is found again. */
        const val KIND = "kind"
        val SERVICE = "https://www.googleapis.com/".toHttpUrl()

        /** The part of the account that belongs to the app and that no folder shows. */
        const val HIDDEN = "appDataFolder"
        private const val FOLDER = "application/vnd.google-apps.folder"
        private const val FIELDS = "id,name,size,modifiedTime,description,parents,appProperties"
        private const val PIECE = 64 * 1024

        /** The pauses before Drive is asked again after too many requests. */
        private val PAUSES_MS = longArrayOf(1_000L, 2_000L, 4_000L)
        val JSON = "application/json; charset=utf-8".toMediaType()

        private fun describe(label: DriveLabel): JSONObject = JSONObject()
            .put("name", label.name)
            .put("appProperties", JSONObject(label.marks))
            .put("parents", JSONArray().put(label.folder))
            .putOpt("description", label.description.ifEmpty { null })
            .putOpt("contentHints", label.picture?.let(::thumbnail))

        /** Drive takes a picture in the web-safe form of Base64. */
        private fun thumbnail(jpeg: ByteArray): JSONObject = JSONObject().put(
            "thumbnail",
            JSONObject().put("image", Base64.encodeToString(jpeg, Base64.URL_SAFE or Base64.NO_WRAP)).put("mimeType", "image/jpeg"),
        )

        private fun file(o: JSONObject): DriveFile {
            val marks = o.optJSONObject("appProperties") ?: JSONObject()
            return DriveFile(
                id = o.getString("id"),
                name = o.optString("name"),
                bytes = o.optString("size").toLongOrNull() ?: 0L,
                changedAt = o.optString("modifiedTime"),
                marks = marks.keys().asSequence().associateWith(marks::getString),
                description = o.optString("description"),
                folder = o.optJSONArray("parents")?.optString(0).orEmpty(),
            )
        }
    }
}
