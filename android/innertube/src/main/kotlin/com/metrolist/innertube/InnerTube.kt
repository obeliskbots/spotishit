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

package com.metrolist.innertube

import com.metrolist.innertube.models.Context
import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.innertube.models.body.*
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.innertube.utils.sha1
import com.metrolist.http.HttpClient
import com.metrolist.http.HttpRequestBuilder
import com.metrolist.http.HttpResponse
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.net.Proxy
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlin.io.encoding.ExperimentalEncodingApi

/** Spotishit: YouTube answered a request with the HTTP status [code] instead of a result. */
class InnerTubeStatusException(val code: Int, text: String) : IllegalStateException("InnerTube HTTP $code: $text")

/**
 * Provide access to InnerTube endpoints.
 * For making HTTP requests, not parsing response: every request returns the text of its answer.
 */
@OptIn(ExperimentalEncodingApi::class)
class InnerTube {
    companion object {
        /**
         * Asked before every request. The host returns false while the listener has chosen to
         * use no internet connection; requests then fail at once with an [java.io.IOException].
         */
        @JvmStatic
        @Volatile
        var networkAllowed: () -> Boolean = { true }

        /** Spotishit: looks up the names of the servers; the host may choose among their addresses. */
        @JvmStatic
        @Volatile
        var dns: okhttp3.Dns = okhttp3.Dns.SYSTEM

        /** Spotishit: the connections of every client, kept in one place so the host can close idle ones. */
        @JvmStatic
        val connections = okhttp3.ConnectionPool(
            10, // maxIdleConnections
            5, // keepAliveDuration
            java.util.concurrent.TimeUnit.MINUTES
        )

        /** Writes the requests and reads the answers. */
        @OptIn(ExperimentalSerializationApi::class)
        internal val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }
    }

    private var httpClient = createClient()

    var locale = YouTubeLocale(
        gl = Locale.getDefault().country,
        hl = Locale.getDefault().toLanguageTag()
    )
    var visitorData: String? = null
    var dataSyncId: String? = null
    var cookie: String? = null
        set(value) {
            field = value
            cookieMap = if (value == null) emptyMap() else parseCookieString(value)
        }
    private var cookieMap = emptyMap<String, String>()

    var proxy: Proxy? = null
        set(value) {
            field = value
            httpClient = createClient()
        }
    
    var proxyAuth: String? = null
        set(value) {
            field = value
            httpClient = createClient()
        }

    var useLoginForBrowse: Boolean = false

    private fun createClient(): HttpClient {
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (!networkAllowed()) throw IOException("Offline mode")
                chain.proceed(chain.request())
            }
            .connectionPool(connections)
            .dns { host -> dns.lookup(host) }
            .callTimeout(60, TimeUnit.SECONDS)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .proxy(proxy)
        proxyAuth?.let { auth ->
            client.proxyAuthenticator { _, response ->
                response.request.newBuilder()
                    .header("Proxy-Authorization", auth)
                    .build()
            }
        }
        return HttpClient(client.build(), YouTubeClient.API_URL_YOUTUBE_MUSIC) {
            header("Accept", "application/json")
            // Use the user's locale instead of hardcoding en-US so region-specific
            // catalogs and language-matched recommendations are returned.
            header("Accept-Language", "${locale.hl},${locale.gl};q=0.9,en;q=0.8")
            header("Cache-Control", "no-cache")
        }
    }

    private fun HttpRequestBuilder.ytClient(client: YouTubeClient, setLogin: Boolean = false) {
        header("X-Goog-Api-Format-Version", "1")
        header("X-YouTube-Client-Name", client.clientId /* Not a typo. The Client-Name header does contain the client id. */)
        header("X-YouTube-Client-Version", client.clientVersion)
        header("X-Origin", YouTubeClient.ORIGIN_YOUTUBE_MUSIC)
        header("Referer", YouTubeClient.REFERER_YOUTUBE_MUSIC)
        header("User-Agent", client.userAgent)
        visitorData?.let { header("X-Goog-Visitor-Id", it) }
        if (setLogin && client.loginSupported) {
            cookie?.let { cookie ->
                header("cookie", cookie)
                if ("SAPISID" !in cookieMap) return@let
                val currentTime = System.currentTimeMillis() / 1000
                val sapisidHash = sha1("$currentTime ${cookieMap["SAPISID"]} ${YouTubeClient.ORIGIN_YOUTUBE_MUSIC}")
                header("Authorization", "SAPISIDHASH ${currentTime}_${sapisidHash}")
            }
        }
        parameter("prettyPrint", false)
    }

    /** The text of a successful answer; any other status throws. */
    private fun HttpResponse.text(): String {
        if (status.value !in 200..299) throw InnerTubeStatusException(status.value, bodyAsText().take(200))
        return bodyAsText()
    }

    /**
     * Simple retry wrapper for transient IO errors (socket aborts, timeouts).
     * Retries the given block up to [maxAttempts] times with exponential backoff.
     * Cancellation is respected since [delay] will throw if the coroutine is cancelled.
     */
    private suspend fun <T> withRetry(
        maxAttempts: Int = 3,
        initialDelay: Long = 500L,
        factor: Double = 2.0,
        block: suspend () -> T,
    ): T {
        var currentDelay = initialDelay
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                if (!networkAllowed()) throw e
                attempt++
                if (attempt >= maxAttempts) throw e
                delay(currentDelay)
                currentDelay = (currentDelay * factor).toLong()
            }
        }
    }

    suspend fun search(
        client: YouTubeClient,
        query: String? = null,
        params: String? = null,
        continuation: String? = null,
    ) = withRetry {
        httpClient.post("search") {
            ytClient(client, setLogin = useLoginForBrowse)
            setJson(json.encodeToString(
                SearchBody(
                    context = client.toContext(
                        locale,
                        visitorData,
                        if (useLoginForBrowse) dataSyncId else null
                    ),
                    query = query,
                    params = params
                )
            ))
            parameter("continuation", continuation)
            parameter("ctoken", continuation)
        }.text()
    }

    suspend fun player(
        client: YouTubeClient,
        videoId: String,
        playlistId: String?,
        signatureTimestamp: Int?,
        poToken: String? = null,
    ) = withRetry {
        httpClient.post("player") {
            ytClient(client, setLogin = true)
            setJson(json.encodeToString(
                PlayerBody(
                    context = client.toContext(locale, visitorData, dataSyncId).let {
                        if (client.isEmbedded) {
                            it.copy(
                                thirdParty = Context.ThirdParty(
                                    embedUrl = "https://www.youtube.com/watch?v=${videoId}"
                                )
                            )
                        } else it
                    },
                    videoId = videoId,
                    playlistId = playlistId,
                    playbackContext = if (client.useSignatureTimestamp && signatureTimestamp != null) {
                        PlayerBody.PlaybackContext(
                            PlayerBody.PlaybackContext.ContentPlaybackContext(
                                signatureTimestamp
                            )
                        )
                    } else null,
                    serviceIntegrityDimensions = if (client.useWebPoTokens && poToken != null) {
                        PlayerBody.ServiceIntegrityDimensions(poToken)
                    } else null,
                )
            ))
        }.text()
    }

    suspend fun getSwJsData() = withRetry { httpClient.get("https://music.youtube.com/sw.js_data").text() }
}
