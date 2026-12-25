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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Gives the phone of a test a working connection. */
internal fun online(context: Context) {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = ShadowNetworkCapabilities.newInstance()
    shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
}

/** A Google Drive in memory that answers the requests of [DriveApi] as the service does. */
internal class FakeDrive : Interceptor {
    class Entry(val id: String, val about: JSONObject, var content: ByteArray, var changedAt: String) {
        val name: String get() = about.getString("name")
        val marks: JSONObject get() = about.optJSONObject("appProperties") ?: JSONObject()
        val parent: String get() = about.optJSONArray("parents")?.optString(0) ?: ROOT
        val hidden: Boolean get() = parent == DriveApi.HIDDEN
        val isFolder: Boolean get() = about.optString("mimeType").endsWith(".folder")
    }

    val files = LinkedHashMap<String, Entry>()
    val requests = ArrayList<String>()

    /** The tokens that are accepted; every other one is answered with 401. */
    var accepted = setOf("token")

    /** The reason with which uploads are refused, or null. */
    var refuses: String? = null

    /** Whether the question about the account is answered with an error. */
    var aboutFails = false

    /** The bytes that are used of the fifteen gigabytes of the account. */
    var used = 4_000_000_000L

    /** Runs before a file is taken. */
    var onUpload: () -> Unit = {}

    /** Runs once a large file was taken, before that is answered. */
    var onTaken: () -> Unit = {}

    /** How many of the next uploads and removals the service fails with. */
    var failures = 0

    /** Where a file lies, as the folders down to it with its own name. */
    fun place(entry: Entry): String = files[entry.parent]?.let { place(it) + "/" }.orEmpty() + entry.name

    /** The most files in one answer to a list. */
    var page = 1_000
    private val uploads = HashMap<String, JSONObject>()
    private var clock = 0
    private var made = 0

    fun api(token: (Boolean) -> String? = { "token" }) =
        DriveApi(token = token, client = OkHttpClient.Builder().addInterceptor(this).build())

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        val access = request.header("Authorization").orEmpty().removePrefix("Bearer ")
        val id = path.substringAfter("files/", "")
        return when {
            access !in accepted -> request.answer("{}", 401)
            path == "/drive/v3/about" && aboutFails -> request.answer("{}", 500)
            path == "/drive/v3/about" -> request.answer(ABOUT.format(used))
            failures > 0 && (path.startsWith("/upload/") || request.method == "DELETE") -> request.answer("{}", 503).also { failures-- }
            path.startsWith("/upload/") -> upload(request, id)
            path == "/drive/v3/files" && request.method == "GET" -> request.answer(list(request))
            path == "/drive/v3/files" -> request.answer(store(JSONObject(request.body!!.text()), ByteArray(0)))
            id !in files -> request.answer("{}", 404)
            request.method == "DELETE" -> request.answer("").also { files.remove(id) }
            request.method == "PATCH" -> request.answer(mark(files.getValue(id), JSONObject(request.body!!.text())))
            else -> content(request, files.getValue(id).content)
        }
    }

    private fun mark(file: Entry, change: JSONObject): String {
        val marks = change.getJSONObject("appProperties")
        for (name in marks.keys()) file.marks.put(name, marks.get(name))
        return describe(file)
    }

    private fun content(request: Request, all: ByteArray): Response {
        val range = request.header("Range") ?: return request.answer(all)
        val (from, to) = range.removePrefix("bytes=").split('-').map(String::toInt)
        return request.answer(all.copyOfRange(from, minOf(to + 1, all.size)), 206)
    }

    private fun upload(request: Request, id: String): Response {
        refuses?.let { return request.answer("""{"error":{"errors":[{"reason":"$it"}]}}""", 403) }
        val session = request.url.queryParameter("session")
        val body = request.body!!
        onUpload()
        return when {
            session != null -> request.answer(store(uploads.getValue(session), body.bytes())).also { onTaken() }
            request.url.queryParameter("uploadType") == "resumable" -> {
                uploads["${uploads.size}"] = JSONObject(body.text())
                request.answer("", header = "Location" to "https://www.googleapis.com/upload/drive/v3/files?session=${uploads.size - 1}")
            }
            else -> {
                val (about, content) = (body as MultipartBody).parts.map { it.body.bytes() }
                val label = JSONObject(String(about))
                val earlier = files[id]
                if (earlier == null) request.answer(store(label, content))
                else {
                    check(!label.has("parents")) { "The folder is not changed this way" }
                    for (name in label.keys()) earlier.about.put(name, label.get(name))
                    request.url.queryParameter("addParents")?.let { earlier.about.put("parents", JSONArray().put(it)) }
                    earlier.content = content
                    earlier.changedAt = now()
                    request.answer(describe(earlier))
                }
            }
        }
    }

    private fun list(request: Request): String {
        val what = request.url.queryParameter("q")!!
        val marks = MARK.findAll(what).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val kinds = marks.filter { it.first == DriveApi.KIND }.mapTo(HashSet()) { it.second }
        val others = marks.filter { it.first != DriveApi.KIND }
        val hidden = request.url.queryParameter("spaces") == DriveApi.HIDDEN
        val from = request.url.queryParameter("pageToken")?.toInt() ?: 0
        val found = files.values.filter { file ->
            file.hidden == hidden && others.all { (mark, value) -> file.marks.optString(mark) == value } &&
                if (kinds.isEmpty()) file.isFolder else file.marks.optString(DriveApi.KIND) in kinds
        }
        val answer = JSONObject().put("files", JSONArray(found.drop(from).take(page).map { JSONObject(describe(it)) }))
        if (found.size > from + page) answer.put("nextPageToken", "${from + page}")
        return answer.toString()
    }

    private fun store(about: JSONObject, content: ByteArray): String {
        val entry = Entry("file${++made}", about, content, now())
        files[entry.id] = entry
        return describe(entry)
    }

    private fun describe(entry: Entry): String = JSONObject()
        .put("id", entry.id).put("name", entry.about.optString("name")).put("size", "${entry.content.size}")
        .put("modifiedTime", entry.changedAt).put("appProperties", entry.marks)
        .put("description", entry.about.optString("description")).put("parents", JSONArray().put(entry.parent)).toString()

    private fun now() = "2026-12-23T10:00:%02d.000Z".format(clock++)

    private fun RequestBody.bytes(): ByteArray = Buffer().also(::writeTo).readByteArray()

    private fun RequestBody.text(): String = String(bytes())

    private fun Request.answer(text: String, code: Int = 200, header: Pair<String, String>? = null): Response =
        answer(text.toByteArray(), code, header)

    private fun Request.answer(content: ByteArray, code: Int = 200, header: Pair<String, String>? = null): Response = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(code).message("").body(content.toResponseBody("application/json".toMediaType()))
        .apply { if (header != null) header(header.first, header.second) }
        .build()

    private companion object {
        const val ROOT = "root"
        val MARK = Regex("key='([^']*)' and value='([^']*)'")
        const val ABOUT = """{"user":{"displayName":"Ada","emailAddress":"ada@example.com"},"storageQuota":{"limit":"15000000000","usage":"%d"}}"""
    }
}
