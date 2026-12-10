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

package com.music.spotui.auth

import android.content.Context
import android.net.http.HttpEngine
import android.net.http.HttpException
import android.net.http.UploadDataProvider
import android.net.http.UploadDataSink
import android.net.http.UrlRequest
import android.net.http.UrlResponseInfo
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Relays same-origin Spotify login POST requests (`/login/code/send`, `/login/code/verify`,
 * `/login/password`, `/api/login`) from the embedded sign-in [WebView] through Android 14+'s
 * platform [HttpEngine] (Chromium Cronet) or OkHttp on older Android versions.
 *
 * Spotify's accounts service rejects certain email-code and password POST requests sent directly
 * by Android WebView's fetch stack. Relaying them through the platform HTTP engine with clean
 * same-origin browser headers and syncing `Set-Cookie` responses back into [CookieManager]
 * allows email-code and password sign-in to succeed inside the embedded sign-in page.
 */
class SpotifyLoginTransport(
    private val view: WebView,
    private val cookieJar: () -> CookieManager = { CookieManager.getInstance() },
) {
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    /** Installs the WebMessage listener and document-start fetch relay script on [view]. */
    fun install() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            return
        }
        WebViewCompat.addWebMessageListener(
            view,
            BRIDGE_NAME,
            setOf(ORIGIN),
        ) { _, message, origin, isMainFrame, _ ->
            if (isMainFrame && origin.toString() == ORIGIN) {
                message.data?.let(::handleBridgeMessage)
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, FETCH_RELAY_SCRIPT, setOf(ORIGIN))
    }

    private fun handleBridgeMessage(raw: String) {
        val payload = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val url = payload.optString("url")
        val method = payload.optString("method")
        val body = payload.optString("body")
        if (!isAllowedRequest(method, url) || body.length > MAX_BODY_BYTES) return

        val id = payload.optInt("id", -1)
        val doc = payload.optString("doc")
        val givenHeaders = payload.optJSONObject("headers") ?: JSONObject()

        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", view.settings.userAgentString)
            .header("Origin", ORIGIN)
            .header("Referer", view.url?.takeIf { it.startsWith("$ORIGIN/") } ?: "$ORIGIN/")

        var contentType = "application/json"
        for (key in givenHeaders.keys()) {
            val lower = key.lowercase()
            if (lower in STRIPPED_HEADERS) continue
            val value = givenHeaders.optString(key)
            if (value.isNotEmpty()) {
                if (lower == "content-type") contentType = value
                requestBuilder.header(key, value)
            }
        }

        requestBuilder
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("sec-ch-ua-mobile", "?1")
            .header("sec-ch-ua-platform", "\"Android\"")
        val brands = payload.optString("brands")
        if (brands.isNotEmpty()) {
            requestBuilder.header("sec-ch-ua", brands)
        }

        cookieJar().getCookie(url)?.takeIf { it.isNotEmpty() }?.let {
            requestBuilder.header("Cookie", it)
        }

        val mediaType = runCatching { contentType.toMediaType() }
            .getOrElse { "application/json".toMediaType() }
        val request = requestBuilder.post(body.toRequestBody(mediaType)).build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PlatformHttpEngine.fetch(
                context = view.context.applicationContext,
                url = url,
                method = method,
                headers = request.headers,
                body = body,
            ) { code, headers, text ->
                val setCookies = headers
                    .filter { it.first.equals("set-cookie", ignoreCase = true) }
                    .map { it.second }
                val respContentType = headers
                    .firstOrNull { it.first.equals("content-type", ignoreCase = true) }
                    ?.second
                    ?: "application/json"
                complete(id, doc, code, respContentType, text, setCookies)
            }
            return
        }

        okHttp.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                complete(id, doc, 0, "application/json", "", emptyList())
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val text = runCatching { r.body.string() }.getOrElse { "" }
                    val respContentType = r.header("content-type") ?: "application/json"
                    complete(id, doc, r.code, respContentType, text, r.headers.values("set-cookie"))
                }
            }
        })
    }

    private fun complete(
        id: Int,
        doc: String,
        status: Int,
        contentType: String,
        body: String,
        setCookies: List<String>,
    ) {
        view.post {
            val jar = cookieJar()
            setCookies.forEach { jar.setCookie(ORIGIN, it) }
            jar.flush()
            Log.d(TAG, "Relayed login POST -> HTTP $status (cookies=${setCookies.size})")
            val reply = JSONObject()
                .put("id", id)
                .put("doc", doc)
                .put("status", status)
                .put("contentType", contentType)
                .put("body", body)
            view.evaluateJavascript(
                "window.__spotishitLoginReply && window.__spotishitLoginReply($reply)",
                null,
            )
        }
    }

    companion object {
        private const val TAG = "SpotifyLoginTransport"
        private const val ORIGIN = "https://accounts.spotify.com"
        private const val BRIDGE_NAME = "SpotishitLoginNet"
        private const val MAX_BODY_BYTES = 65_536

        private val STRIPPED_HEADERS = setOf(
            "cookie",
            "host",
            "content-length",
            "x-requested-with",
            "user-agent",
            "origin",
            "referer",
        )

        private val ALLOWED_PATHS = setOf(
            "/login/code/send",
            "/login/code/verify",
            "/login/password",
            "/api/login",
            "/v2/api/login",
        )

        /**
         * Returns true when [method] and [url] match a supported Spotify login POST endpoint on
         * `https://accounts.spotify.com`.
         */
        @JvmStatic
        fun isAllowedRequest(method: String, url: String): Boolean = runCatching {
            val uri = URI(url)
            method.equals("POST", ignoreCase = true) &&
                uri.scheme == "https" &&
                uri.host == "accounts.spotify.com" &&
                (uri.port == -1 || uri.port == 443) &&
                uri.userInfo == null &&
                uri.path in ALLOWED_PATHS
        }.getOrDefault(false)

        private val FETCH_RELAY_SCRIPT = """
            (() => {
              if (window !== window.top || window.__spotishitLoginReply || !window.$BRIDGE_NAME) return;
              const allowed = new Set([
                '/login/code/send',
                '/login/code/verify',
                '/login/password',
                '/api/login',
                '/v2/api/login'
              ]);
              const original = window.fetch.bind(window);
              const pending = new Map();
              const doc = Math.random().toString(36).slice(2);
              let seq = 0;
              window.__spotishitLoginReply = r => {
                if (!r || r.doc !== doc) return;
                const p = pending.get(r.id);
                if (!p) return;
                clearTimeout(p.timer);
                pending.delete(r.id);
                if (!r.status) {
                  p.reject(new TypeError('Login network request failed'));
                } else {
                  p.resolve(new Response(r.body, {
                    status: r.status,
                    headers: { 'content-type': r.contentType || 'application/json' }
                  }));
                }
              };
              window.fetch = async (input, init) => {
                const req = new Request(input, init);
                const u = new URL(req.url);
                if (u.origin !== '$ORIGIN' || req.method.toUpperCase() !== 'POST' || !allowed.has(u.pathname)) {
                  return original(input, init);
                }
                const body = await req.clone().text();
                if (body.length > $MAX_BODY_BYTES) {
                  throw new TypeError('Login request too large');
                }
                return new Promise((resolve, reject) => {
                  const id = ++seq;
                  const timer = setTimeout(() => {
                    pending.delete(id);
                    reject(new TypeError('Login request timed out'));
                  }, 28000);
                  pending.set(id, { resolve, reject, timer });
                  const brands = (navigator.userAgentData && navigator.userAgentData.brands
                    ? navigator.userAgentData.brands
                    : []).map(b => '"' + b.brand + '";v="' + b.version + '"').join(', ');
                  window.$BRIDGE_NAME.postMessage(JSON.stringify({
                    id,
                    doc,
                    url: req.url,
                    method: req.method,
                    headers: Object.fromEntries(req.headers),
                    brands,
                    body
                  }));
                });
              };
            })();
        """.trimIndent()
    }
}

/** Upload provider backed by an in-memory byte array for Android 14+ [HttpEngine]. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private class MemoryUploadProvider(private val bytes: ByteArray) : UploadDataProvider() {
    private var offset = 0

    override fun getLength(): Long = bytes.size.toLong()

    override fun read(uploadDataSink: UploadDataSink, byteBuffer: ByteBuffer) {
        val count = minOf(byteBuffer.remaining(), bytes.size - offset)
        byteBuffer.put(bytes, offset, count)
        offset += count
        uploadDataSink.onReadSucceeded(false)
    }

    override fun rewind(uploadDataSink: UploadDataSink) {
        offset = 0
        uploadDataSink.onRewindSucceeded()
    }
}

/** Thin wrapper around Android 14+'s built-in [HttpEngine] (Cronet). */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object PlatformHttpEngine {
    @Volatile
    private var engine: HttpEngine? = null

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "spotishit-login-http").apply { isDaemon = true }
    }

    private fun getEngine(context: Context): HttpEngine =
        engine ?: synchronized(this) {
            engine ?: HttpEngine.Builder(context)
                .setEnableBrotli(true)
                .build()
                .also { engine = it }
        }

    fun fetch(
        context: Context,
        url: String,
        method: String,
        headers: Headers,
        body: String,
        onComplete: (status: Int, headers: List<Pair<String, String>>, text: String) -> Unit,
    ) {
        val output = ByteArrayOutputStream()
        val callback = object : UrlRequest.Callback {
            override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
                request.followRedirect()
            }

            override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) {
                request.read(ByteBuffer.allocateDirect(32 * 1024))
            }

            override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, byteBuffer: ByteBuffer) {
                byteBuffer.flip()
                val chunk = ByteArray(byteBuffer.remaining())
                byteBuffer.get(chunk)
                output.write(chunk)
                byteBuffer.clear()
                request.read(byteBuffer)
            }

            override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) {
                val respHeaders = info.headers.asList.map { it.key to it.value }
                onComplete(info.httpStatusCode, respHeaders, output.toString(Charsets.UTF_8.name()))
            }

            override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: HttpException) {
                onComplete(0, emptyList(), "")
            }

            override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) {
                onComplete(0, emptyList(), "")
            }
        }

        runCatching {
            val builder = getEngine(context)
                .newUrlRequestBuilder(url, executor, callback)
                .setHttpMethod(method)
            headers.forEach { (name, value) ->
                if (!name.equals("Accept-Encoding", ignoreCase = true)) {
                    builder.addHeader(name, value)
                }
            }
            if (headers["Content-Type"] == null) {
                builder.addHeader("Content-Type", "application/json")
            }
            builder.setUploadDataProvider(MemoryUploadProvider(body.toByteArray(Charsets.UTF_8)), executor)
            builder.build().start()
        }.onFailure {
            onComplete(0, emptyList(), "")
        }
    }
}
