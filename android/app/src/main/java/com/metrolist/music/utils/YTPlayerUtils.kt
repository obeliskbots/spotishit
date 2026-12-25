/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.media3.common.PlaybackException
import com.metrolist.innertube.NewPipeExtractor
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.innertube.models.YouTubeClient.Companion.ANDROID_CREATOR
import com.metrolist.innertube.models.YouTubeClient.Companion.ANDROID_VR_1_43_32
import com.metrolist.innertube.models.YouTubeClient.Companion.ANDROID_VR_1_61_48
import com.metrolist.innertube.models.YouTubeClient.Companion.ANDROID_VR_NO_AUTH
import com.metrolist.innertube.models.YouTubeClient.Companion.IOS
import com.metrolist.innertube.models.YouTubeClient.Companion.IPADOS
import com.metrolist.innertube.models.YouTubeClient.Companion.MOBILE
import com.metrolist.innertube.models.YouTubeClient.Companion.TVHTML5
import com.metrolist.innertube.models.YouTubeClient.Companion.TVHTML5_SIMPLY_EMBEDDED_PLAYER
import com.metrolist.innertube.models.YouTubeClient.Companion.VISIONOS
import com.metrolist.innertube.models.YouTubeClient.Companion.WEB
import com.metrolist.innertube.models.YouTubeClient.Companion.WEB_CREATOR
import com.metrolist.innertube.models.YouTubeClient.Companion.WEB_REMIX
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.music.utils.YTPlayerUtils.MAIN_CLIENT
import com.metrolist.music.utils.YTPlayerUtils.STREAM_FALLBACK_CLIENTS
import com.metrolist.music.utils.YTPlayerUtils.validateStatus
import com.metrolist.music.utils.potoken.PoTokenGenerator
import com.metrolist.music.utils.potoken.PoTokenResult
import com.music.spotui.plugin.host.media.StreamHeads
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import com.music.spotui.net.RefusedByMediaServer
import com.music.spotui.net.YouTubeNetwork
import timber.log.Timber
import java.util.concurrent.TimeUnit

object YTPlayerUtils {
    private const val logTag = "YTPlayerUtils"
    private const val TAG = "YTPlayerUtils"

    private val httpClient = com.music.spotui.net.SharedHttp.base.newBuilder()
        .proxy(YouTube.proxy)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor(com.music.spotui.net.KnownRedirects())
        .dns(com.music.spotui.net.YouTubeNetwork)
        .build()

    /**
     * Spotishit: the client that every reader of YouTube's media goes through, so the check of an
     * address, the measurement of an opening and the players use the same connections.
     */
    val mediaCalls: okhttp3.Call.Factory get() = httpClient

    /** Spotishit: runs the checks of addresses that are already in use. */
    private val checks = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val poTokenGenerator = PoTokenGenerator()

    private val MAIN_CLIENT: YouTubeClient = WEB_REMIX

    private val STREAM_FALLBACK_CLIENTS: Array<YouTubeClient> = arrayOf(
        TVHTML5_SIMPLY_EMBEDDED_PLAYER,  // Try embedded player first for age-restricted content
        TVHTML5,
        ANDROID_VR_1_43_32,
        ANDROID_VR_1_61_48,
        ANDROID_CREATOR,
        IPADOS,
        ANDROID_VR_NO_AUTH,
        MOBILE,
        IOS,
        WEB,
        WEB_CREATOR
    )
    data class PlaybackData(
        val audioConfig: PlayerResponse.PlayerConfig.AudioConfig?,
        val videoDetails: PlayerResponse.VideoDetails?,
        val playbackTracking: PlayerResponse.PlaybackTracking?,
        val format: PlayerResponse.StreamingData.Format,
        val streamUrl: String,
        val streamExpiresInSeconds: Int,
    )
    /**
     * Custom player response intended to use for playback.
     * Metadata like audioConfig and videoDetails are from [MAIN_CLIENT].
     * Format & stream can be from [MAIN_CLIENT] or [STREAM_FALLBACK_CLIENTS].
     */
    suspend fun playerResponseForPlayback(
        videoId: String,
        playlistId: String? = null,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
    ): Result<PlaybackData> = runCatching {
        Timber.tag(TAG).d("=== PLAYER RESPONSE FOR PLAYBACK ===")
        Timber.tag(TAG).d("videoId: $videoId")
        Timber.tag(TAG).d("playlistId: $playlistId")
        Timber.tag(TAG).d("audioQuality: $audioQuality")

        // Check if this is an uploaded/privately owned track
        val isUploadedTrack = playlistId == "MLPT" || playlistId?.contains("MLPT") == true
        Timber.tag(TAG).d("Content type detection (preliminary):")
        Timber.tag(TAG).d("  isUploadedTrack (from playlistId): $isUploadedTrack")

        val isLoggedIn = YouTube.cookie != null
        Timber.tag(TAG).d("Authentication status: ${if (isLoggedIn) "LOGGED_IN" else "ANONYMOUS"}")

        // Get signature timestamp (same as before for normal content)
        val signatureTimestamp = getSignatureTimestampOrNull(videoId)
        Timber.tag(logTag).d("Signature timestamp: ${signatureTimestamp.timestamp}")

        // Generate PoToken. The visitor data it needs is requested on the first YouTube lookup.
        if (!isLoggedIn) com.music.spotui.net.YouTubeSession.awaitVisitorData()
        var poToken: PoTokenResult? = null
        val sessionId = if (isLoggedIn) YouTube.dataSyncId else YouTube.visitorData
        val mainClientNeedsPoToken = MAIN_CLIENT.useWebPoTokens
        if (mainClientNeedsPoToken && sessionId != null) {
            Timber.tag(logTag).d("Generating PoToken for WEB_REMIX with sessionId")
            try {
                poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
                if (poToken != null) {
                    Timber.tag(logTag).d("PoToken generated successfully")
                }
            } catch (e: Exception) {
                Timber.tag(logTag).e(e, "PoToken generation failed: ${e.message}")
            }
        }
        // If MAIN_CLIENT needs a PoToken but we couldn't get one (WebView missing, JS
        // blocked, network hostile), WEB_REMIX will return streams that 403 on play.
        // Skip it and go straight to the fallback chain.
        val skipMainClient = mainClientNeedsPoToken && poToken == null
        if (skipMainClient) {
            Timber.tag(TAG).w("PoToken unavailable — skipping MAIN_CLIENT and using fallback chain directly")
        }

        // Try WEB_REMIX with signature timestamp and poToken (same as before)
        Timber.tag(logTag).d("Attempting to get player response using MAIN_CLIENT: ${MAIN_CLIENT.clientName}")
        var mainPlayerResponse = YouTube.player(videoId, playlistId, MAIN_CLIENT, signatureTimestamp.timestamp, poToken?.playerRequestPoToken).getOrThrow()

        // Debug uploaded track response
        if (isUploadedTrack || playlistId?.contains("MLPT") == true) {
            println("[PLAYBACK_DEBUG] Main player response status: ${mainPlayerResponse.playabilityStatus.status}")
            println("[PLAYBACK_DEBUG] Playability reason: ${mainPlayerResponse.playabilityStatus.reason}")
            println("[PLAYBACK_DEBUG] Video details: title=${mainPlayerResponse.videoDetails?.title}, videoId=${mainPlayerResponse.videoDetails?.videoId}")
            println("[PLAYBACK_DEBUG] Streaming data null? ${mainPlayerResponse.streamingData == null}")
            println("[PLAYBACK_DEBUG] Adaptive formats count: ${mainPlayerResponse.streamingData?.adaptiveFormats?.size ?: 0}")
        }

        var usedAgeRestrictedClient: YouTubeClient? = null
        val wasOriginallyAgeRestricted: Boolean

        // Check if WEB_REMIX response indicates age-restricted
        val mainStatus = mainPlayerResponse.playabilityStatus.status
        val isAgeRestrictedFromResponse = mainStatus in listOf("AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED", "LOGIN_REQUIRED", "CONTENT_CHECK_REQUIRED")
        wasOriginallyAgeRestricted = isAgeRestrictedFromResponse

        if (isAgeRestrictedFromResponse && isLoggedIn) {
            // Age-restricted: use WEB_CREATOR directly (no NewPipe needed from here)
            Timber.tag(logTag).d("Age-restricted detected, using WEB_CREATOR")
            Timber.tag(TAG).i("Age-restricted: using WEB_CREATOR for videoId=$videoId")
            val creatorResponse = YouTube.player(videoId, playlistId, WEB_CREATOR, null, null).getOrNull()
            if (creatorResponse?.playabilityStatus?.status == "OK") {
                Timber.tag(logTag).d("WEB_CREATOR works for age-restricted content")
                mainPlayerResponse = creatorResponse
                usedAgeRestrictedClient = WEB_CREATOR
            }
        }

        // If we still don't have a valid response, throw

        val audioConfig = mainPlayerResponse.playerConfig?.audioConfig
        val videoDetails = mainPlayerResponse.videoDetails
        val playbackTracking = mainPlayerResponse.playbackTracking
        var format: PlayerResponse.StreamingData.Format? = null
        var streamUrl: String? = null
        var streamExpiresInSeconds: Int? = null
        var streamPlayerResponse: PlayerResponse? = null
        val retryMainPlayerResponse: PlayerResponse? = if (usedAgeRestrictedClient != null) mainPlayerResponse else null

        // Check current status
        val currentStatus = mainPlayerResponse.playabilityStatus.status
        val isAgeRestricted = currentStatus in listOf("AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED", "LOGIN_REQUIRED", "CONTENT_CHECK_REQUIRED")

        if (isAgeRestricted) {
            Timber.tag(logTag).d("Content is still age-restricted (status: $currentStatus), will try fallback clients")
            Timber.tag(TAG)
                .i("Age-restricted content detected: videoId=$videoId, status=$currentStatus")
        }

        // Check if this is a privately owned track (uploaded song)
        val isPrivateTrack = mainPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"

        // For private tracks: use TVHTML5 (index 1) with PoToken + n-transform
        // For age-restricted: skip main client, start with fallbacks
        // For normal content: standard order
        val startIndex = when {
            isPrivateTrack -> 1  // TVHTML5
            isAgeRestricted -> 0
            skipMainClient -> 0  // MAIN_CLIENT streams unplayable without PoToken
            else -> -1
        }

        for (clientIndex in (startIndex until STREAM_FALLBACK_CLIENTS.size)) {
            // reset for each client
            format = null
            streamUrl = null
            streamExpiresInSeconds = null

            // decide which client to use for streams and load its player response
            val client: YouTubeClient
            if (clientIndex == -1) {
                // try with streams from main client first (use retry response if available)
                client = MAIN_CLIENT
                streamPlayerResponse = retryMainPlayerResponse ?: mainPlayerResponse
                Timber.tag(logTag).d("Trying stream from MAIN_CLIENT: ${client.clientName}")
            } else {
                // after main client use fallback clients
                client = STREAM_FALLBACK_CLIENTS[clientIndex]
                Timber.tag(logTag).d("Trying fallback client ${clientIndex + 1}/${STREAM_FALLBACK_CLIENTS.size}: ${client.clientName}")

                if (client.loginRequired && !isLoggedIn && YouTube.cookie == null) {
                    // skip client if it requires login but user is not logged in
                    Timber.tag(logTag).d("Skipping client ${client.clientName} - requires login but user is not logged in")
                    continue
                }

                Timber.tag(logTag).d("Fetching player response for fallback client: ${client.clientName}")
                // Only pass poToken for clients that support it
                val clientPoToken = if (client.useWebPoTokens) poToken?.playerRequestPoToken else null
                // Skip signature timestamp for age-restricted (faster), use it for normal content
                val clientSigTimestamp = if (wasOriginallyAgeRestricted) null else signatureTimestamp.timestamp
                streamPlayerResponse =
                    YouTube.player(videoId, playlistId, client, clientSigTimestamp, clientPoToken).getOrNull()
            }

            // YouTube content substitution guard: a client with a mismatched
            // session can return a playable response for a DIFFERENT video (the
            // classic "plays the wrong song" bug). Never accept streams whose
            // videoId doesn't match what we asked for.
            val returnedVideoId = streamPlayerResponse?.videoDetails?.videoId
            if (returnedVideoId != null && returnedVideoId != videoId) {
                Timber.tag(TAG).w(
                    "Client ${if (clientIndex == -1) MAIN_CLIENT.clientName else STREAM_FALLBACK_CLIENTS[clientIndex].clientName} " +
                        "returned WRONG video: $returnedVideoId != $videoId — skipping",
                )
                continue
            }

            // process current client response
            if (streamPlayerResponse?.playabilityStatus?.status == "OK") {
                Timber.tag(logTag).d("Player response status OK for client: ${if (clientIndex == -1) MAIN_CLIENT.clientName else STREAM_FALLBACK_CLIENTS[clientIndex].clientName}")

                // Skip NewPipe for age-restricted content (NewPipe doesn't use our auth)
                val responseToUse = if (wasOriginallyAgeRestricted) {
                    Timber.tag(logTag).d("Skipping NewPipe for age-restricted content")
                    streamPlayerResponse
                } else {
                    // Try to get streams using newPipePlayer method
                    val newPipeResponse = YouTube.newPipePlayer(videoId, streamPlayerResponse)
                    newPipeResponse ?: streamPlayerResponse
                }

                format =
                    findFormat(
                        responseToUse,
                        audioQuality,
                        connectivityManager,
                    )

                if (format == null) {
                    Timber.tag(logTag).d("No suitable format found for client: ${if (clientIndex == -1) MAIN_CLIENT.clientName else STREAM_FALLBACK_CLIENTS[clientIndex].clientName}")
                    continue
                }

                Timber.tag(logTag).d("Format found: ${format.mimeType}, bitrate: ${format.bitrate}")

                streamUrl = findUrlOrNull(format, videoId, responseToUse, skipNewPipe = wasOriginallyAgeRestricted)
                if (streamUrl == null) {
                    Timber.tag(logTag).d("Stream URL not found for format")
                    continue
                }

                // Apply n-transform for throttle parameter handling
                val currentClient = if (clientIndex == -1) {
                    usedAgeRestrictedClient ?: MAIN_CLIENT
                } else {
                    STREAM_FALLBACK_CLIENTS[clientIndex]
                }

                // Check if this is a privately owned track
                val isPrivatelyOwnedTrack = streamPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"
                val musicVideoType = streamPlayerResponse.videoDetails?.musicVideoType

                Timber.tag(TAG).d("=== N-TRANSFORM DECISION ===")
                Timber.tag(TAG).d("Content type analysis:")
                Timber.tag(TAG).d("  musicVideoType: $musicVideoType")
                Timber.tag(TAG).d("  isPrivatelyOwnedTrack: $isPrivatelyOwnedTrack")
                Timber.tag(TAG).d("  isUploadedTrack (from playlistId): $isUploadedTrack")
                Timber.tag(TAG).d("  wasOriginallyAgeRestricted: $wasOriginallyAgeRestricted")
                Timber.tag(TAG).d("Client analysis:")
                Timber.tag(TAG).d("  currentClient: ${currentClient.clientName}")
                Timber.tag(TAG).d("  useWebPoTokens: ${currentClient.useWebPoTokens}")

                // Apply n-transform and PoToken for web clients OR for private tracks (including TVHTML5)
                val needsNTransform = currentClient.useWebPoTokens ||
                    currentClient.clientName in listOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5") ||
                    isPrivatelyOwnedTrack

                Timber.tag(TAG).d("N-transform decision:")
                Timber.tag(TAG).d("  needsNTransform: $needsNTransform")
                Timber.tag(TAG).d("  Reason: useWebPoTokens=${currentClient.useWebPoTokens}, " +
                    "clientInList=${currentClient.clientName in listOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5")}, " +
                    "isPrivatelyOwnedTrack=$isPrivatelyOwnedTrack")

                if (needsNTransform) {
                    try {
                        Timber.tag(TAG).d("Applying n-transform to stream URL...")
                        Timber.tag(TAG).d("  Original URL length: ${streamUrl.length}")
                        Timber.tag(TAG).d("  Original URL preview: ${streamUrl.take(100)}...")

                        val originalUrl = streamUrl
                        // Use CipherDeobfuscator for n-transform (fixed implementation)
                        streamUrl = CipherDeobfuscator.transformNParamInUrl(streamUrl)

                        Timber.tag(TAG).d("  Transformed URL length: ${streamUrl.length}")
                        Timber.tag(TAG).d("  URL changed: ${originalUrl != streamUrl}")

                        // Append pot= parameter with streaming data poToken
                        val needsPoToken = (currentClient.useWebPoTokens || isPrivatelyOwnedTrack) && poToken?.streamingDataPoToken != null
                        Timber.tag(TAG).d("PoToken decision:")
                        Timber.tag(TAG).d("  needsPoToken: $needsPoToken")
                        Timber.tag(TAG).d("  hasStreamingDataPoToken: ${poToken?.streamingDataPoToken != null}")

                        if (needsPoToken) {
                            Timber.tag(TAG).d("Appending pot= parameter to stream URL")
                            val separator = if ("?" in streamUrl) "&" else "?"
                            streamUrl = "${streamUrl}${separator}pot=${Uri.encode(poToken.streamingDataPoToken)}"
                            Timber.tag(TAG).d("  Final URL length (with pot): ${streamUrl.length}")
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "N-transform or pot append failed: ${e.message}")
                        Timber.tag(TAG).e("Stack trace: ${e.stackTraceToString().take(500)}")
                        // Continue with original URL
                    }
                } else {
                    Timber.tag(TAG).d("Skipping n-transform (not required for this client/content)")
                }

                streamExpiresInSeconds = streamPlayerResponse.streamingData?.expiresInSeconds
                if (streamExpiresInSeconds == null) {
                    Timber.tag(logTag).d("Stream expiration time not found")
                    continue
                }

                Timber.tag(logTag).d("Stream expires in: $streamExpiresInSeconds seconds")

                // Check if this is a privately owned track (uploaded song)
                val isPrivatelyOwned = streamPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"

                if (clientIndex == STREAM_FALLBACK_CLIENTS.size - 1 || isPrivatelyOwned) {
                    /** skip [validateStatus] for last client or private tracks */
                    if (isPrivatelyOwned) {
                        Timber.tag(logTag).d("Skipping validation for privately owned track: ${currentClient.clientName}")
                        println("[PLAYBACK_DEBUG] Using stream without validation for PRIVATELY_OWNED_TRACK")
                    } else {
                        Timber.tag(logTag).d("Using last fallback client without validation: ${STREAM_FALLBACK_CLIENTS[clientIndex].clientName}")
                    }
                    Timber.tag(TAG)
                        .i("Playback: client=${currentClient.clientName}, videoId=$videoId, private=$isPrivatelyOwned")
                    break
                }

                if (validateStatus(streamUrl)) {
                    // working stream found
                    Timber.tag(logTag).d("Stream validated successfully with client: ${currentClient.clientName}")
                    // Log for release builds
                    Timber.tag(TAG).i("Playback: client=${currentClient.clientName}, videoId=$videoId")
                    break
                } else {
                    Timber.tag(logTag).d("Stream validation failed for client: ${currentClient.clientName}")
                }
            } else {
                Timber.tag(logTag).d("Player response status not OK: ${streamPlayerResponse?.playabilityStatus?.status}, reason: ${streamPlayerResponse?.playabilityStatus?.reason}")
            }
        }

        if (streamPlayerResponse == null) {
            Timber.tag(logTag).e("Bad stream player response - all clients failed")
            if (isUploadedTrack) {
                println("[PLAYBACK_DEBUG] FAILURE: All clients failed for uploaded track videoId=$videoId")
            }
            throw Exception("Bad stream player response")
        }

        if (streamPlayerResponse.playabilityStatus.status != "OK") {
            val errorReason = streamPlayerResponse.playabilityStatus.reason
            Timber.tag(logTag).e("Playability status not OK: $errorReason")
            if (isUploadedTrack) {
                println("[PLAYBACK_DEBUG] FAILURE: Playability not OK for uploaded track - status=${streamPlayerResponse.playabilityStatus.status}, reason=$errorReason")
            }
            throw PlaybackException(
                errorReason,
                null,
                PlaybackException.ERROR_CODE_REMOTE_ERROR
            )
        }

        if (streamExpiresInSeconds == null) {
            Timber.tag(logTag).e("Missing stream expire time")
            throw Exception("Missing stream expire time")
        }

        if (format == null) {
            Timber.tag(logTag).e("Could not find format")
            throw Exception("Could not find format")
        }

        if (streamUrl == null) {
            Timber.tag(logTag).e("Could not find stream url")
            throw Exception("Could not find stream url")
        }

        Timber.tag(logTag).d("Successfully obtained playback data with format: ${format.mimeType}, bitrate: ${format.bitrate}")
        if (isUploadedTrack) {
            println("[PLAYBACK_DEBUG] SUCCESS: Got playback data for uploaded track - format=${format.mimeType}, streamUrl=${streamUrl.take(100)}...")
        }
        PlaybackData(
            audioConfig,
            videoDetails,
            playbackTracking,
            format,
            streamUrl,
            streamExpiresInSeconds,
        )
    }.onFailure { e ->
        println("[PLAYBACK_DEBUG] EXCEPTION during playback for videoId=$videoId: ${e::class.simpleName}: ${e.message}")
        e.printStackTrace()
    }

    /**
     * Spotishit: the addresses for playing a YouTube video with its picture. [audioUrl] is the
     * video's own sound track and [videoUrl] its picture without sound; for a [muxed] format both
     * are the same file. [durationMs] is the video's length, 0 when YouTube did not give it.
     * [audioHeaders] and [videoHeaders] are the request headers each address expects (those of
     * the client that issued it), and [rangeBytes] the largest range to ask for in one request.
     */
    data class VideoPlaybackData(
        val audioUrl: String,
        val audioFormat: PlayerResponse.StreamingData.Format,
        val videoUrl: String,
        val videoFormat: PlayerResponse.StreamingData.Format,
        val muxed: Boolean,
        val durationMs: Long,
        val expiresInSeconds: Int,
        val clientName: String,
        val audioHeaders: Map<String, String> = emptyMap(),
        val videoHeaders: Map<String, String> = emptyMap(),
        val rangeBytes: Long = STREAM_RANGE_BYTES,
        /** Spotishit: every picture height the same answer offers, tallest first, for the quality menu. */
        val pictureOptions: List<PictureOption> = emptyList(),
        /** Spotishit: the smallest sound of the video, for comparing its opening with the song's. */
        val opening: OpeningSound? = null,
        /** Spotishit: whether the addresses serve the whole file; settled when the check has ended. */
        val served: Deferred<Boolean> = CompletableDeferred(true),
    )

    /**
     * Spotishit: the address of a small sound of an upload, for reading its opening. [lengthMs] is
     * the upload's length, 0 when YouTube did not give it.
     */
    class OpeningSound(
        val url: String,
        val headers: Map<String, String>,
        val format: PlayerResponse.StreamingData.Format,
        val lengthMs: Long,
    )

    /**
     * Spotishit: one picture-only stream of a video at [height], with the address and headers to
     * read it. Taken from the same answer as the chosen stream, so switching between them needs
     * no new request.
     */
    data class PictureOption(
        val height: Int,
        val url: String,
        val format: PlayerResponse.StreamingData.Format,
        val headers: Map<String, String>,
    )

    /**
     * Spotishit: clients asked for a video's picture and sound, in order. VISIONOS comes first
     * because its answer carries direct addresses for every format, and those addresses serve
     * the whole file. IOS and IPADOS are not used: their addresses served only the opening of
     * each file (about the first minute) and refused later ranges with HTTP 403.
     */
    private val VIDEO_CLIENTS: List<YouTubeClient> = listOf(
        VISIONOS,
        TVHTML5_SIMPLY_EMBEDDED_PLAYER,
        ANDROID_VR_1_43_32,
        ANDROID_VR_1_61_48,
        ANDROID_VR_NO_AUTH,
        ANDROID_CREATOR,
        MOBILE,
        TVHTML5,
        WEB,
    )

    /**
     * Spotishit: clients asked for the sound of a song, in order. Their answers carry direct
     * addresses and need neither a playback token nor YouTube's web player script, so a lookup in
     * the background costs little.
     */
    private val SONG_CLIENTS: List<YouTubeClient> = listOf(VISIONOS, ANDROID_VR_1_43_32, ANDROID_VR_1_61_48, ANDROID_VR_NO_AUTH)

    /** Spotishit: clients whose addresses carry an `n` value that has to be transformed before use. */
    private val N_PARAMETER_CLIENTS = setOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5")

    /** Spotishit: the lowest bitrate the data saver takes for a song, in bits per second. */
    private const val LOW_DATA_BITRATE = 45_000

    /** Spotishit: how much higher an AAC bitrate has to be before it is taken over Opus. */
    private const val OPUS_LEAD = 10_240

    /** Spotishit: every client whose media addresses may be played, to read headers from an address. */
    private val STREAM_HEADER_CLIENTS: List<YouTubeClient> by lazy {
        listOf(
            VISIONOS, TVHTML5_SIMPLY_EMBEDDED_PLAYER, ANDROID_VR_1_43_32, ANDROID_VR_1_61_48, ANDROID_VR_NO_AUTH,
            ANDROID_CREATOR, MOBILE, TVHTML5, WEB, WEB_REMIX, WEB_CREATOR, IOS, IPADOS,
        )
    }

    /** Spotishit: the range size YouTube's media servers serve reliably for most clients. */
    const val STREAM_RANGE_BYTES: Long = 1024L * 1024

    /** Spotishit: the smaller range size for the clients whose addresses refuse larger ranges. */
    const val NARROW_STREAM_RANGE_BYTES: Long = 512L * 1024

    private const val VIDEO_LOG = "SpotishitVideo"

    /**
     * Spotishit: the request headers a YouTube media address expects. The address names the
     * client that issued it in its `c=` and `cver=` values, and the media server compares the
     * request's headers with that client, so the request repeats the client's user agent (and,
     * for browser clients, the page origin). [fallback] is used when the address names no known
     * client.
     */
    internal fun streamHeadersFor(url: String, fallback: YouTubeClient): Map<String, String> {
        val parsed = url.toHttpUrlOrNull()
        val name = parsed?.queryParameter("c")
        val version = parsed?.queryParameter("cver")
        val named = STREAM_HEADER_CLIENTS.filter { name != null && it.clientName.equals(name, ignoreCase = true) }
        val client = named.firstOrNull { it.clientVersion == version } ?: named.firstOrNull() ?: fallback
        val origin = when {
            client.clientName == "WEB_REMIX" -> "https://music.youtube.com"
            client.clientName.startsWith("WEB") || client.clientName == "MWEB" ||
                client.clientName == "TVHTML5" -> "https://www.youtube.com"
            else -> null
        }
        return buildMap {
            put("User-Agent", client.userAgent)
            if (origin != null) {
                put("Origin", origin)
                put("Referer", "$origin/")
            }
        }
    }

    /** Spotishit: the largest range to request at once from [url], by the client that issued it. */
    internal fun streamRangeBytesFor(url: String): Long {
        val name = url.toHttpUrlOrNull()?.queryParameter("c")?.uppercase() ?: return STREAM_RANGE_BYTES
        return if (name == "ANDROID_VR" || name.startsWith("TVHTML5_SIMPLY")) NARROW_STREAM_RANGE_BYTES else STREAM_RANGE_BYTES
    }

    /** Spotishit: a stream's total length, from its format or the address's `clen` value. */
    internal fun streamLength(url: String, format: PlayerResponse.StreamingData.Format?): Long? =
        format?.contentLength?.takeIf { it > 0 }
            ?: url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()?.takeIf { it > 0 }

    /** Spotishit: one media address and the request headers it expects. */
    private class MediaAddress(val url: String, val headers: Map<String, String>)

    /** Spotishit: the playable answer of [client] for [videoId]; its formats become addresses on demand. */
    private class ClientAnswer(
        val client: YouTubeClient,
        private val videoId: String,
        private val response: PlayerResponse,
        val streaming: PlayerResponse.StreamingData,
        private val poToken: PoTokenResult?,
    ) {
        /** Whether the media server refused an address of this answer. */
        var refused = false

        /** The length of the video, 0 when YouTube did not give it. */
        val lengthMs: Long get() = (response.videoDetails?.lengthSeconds?.toLongOrNull() ?: 0L) * 1000L

        /** The sound format for a video on the current network, or null when the answer has none. */
        fun sound(connectivityManager: ConnectivityManager): PlayerResponse.StreamingData.Format? =
            findFormat(response, AudioQuality.AUTO, connectivityManager)

        /** The address of [format], or null when the answer gives none that can be read. */
        suspend fun address(format: PlayerResponse.StreamingData.Format): MediaAddress? {
            val url = findUrlOrNull(format, videoId, response)?.let { prepared(it) } ?: return null
            return MediaAddress(url, streamHeadersFor(url, client))
        }

        private suspend fun prepared(url: String): String {
            if (!client.useWebPoTokens && client.clientName !in N_PARAMETER_CLIENTS) return url
            val transformed = runCatching { CipherDeobfuscator.transformNParamInUrl(url) }.getOrDefault(url)
            val pot = poToken?.streamingDataPoToken?.takeIf { client.useWebPoTokens } ?: return transformed
            return transformed + (if ("?" in transformed) "&" else "?") + "pot=" + Uri.encode(pot)
        }
    }

    /**
     * Spotishit: asks [clients] for [videoId] in their order and returns the first result that [use]
     * makes of an answer. [use] returns null for an answer it cannot play, and the next client is
     * asked. The playback token and the signature timestamp are prepared only for a client that
     * needs them.
     */
    private suspend fun <T : Any> firstUsable(
        videoId: String,
        clients: List<YouTubeClient>,
        use: suspend (ClientAnswer) -> T?,
    ): T {
        val isLoggedIn = YouTube.cookie != null
        if (!isLoggedIn) com.music.spotui.net.YouTubeSession.awaitVisitorData()
        val signatureTimestamp by lazy { getSignatureTimestampOrNull(videoId).timestamp }
        var poToken: PoTokenResult? = null
        var poTokenTried = false
        var lastReason: String? = null
        var refused = false
        for (client in clients) {
            if (client.loginRequired && !isLoggedIn) continue
            if (client.useWebPoTokens && !poTokenTried) {
                poTokenTried = true
                val sessionId = if (isLoggedIn) YouTube.dataSyncId else YouTube.visitorData
                if (sessionId != null) {
                    poToken = runCatching { poTokenGenerator.getWebClientPoToken(videoId, sessionId) }.getOrNull()
                }
            }
            if (client.useWebPoTokens && poToken == null) continue
            val response = com.music.spotui.net.YouTubeSession.withAcceptedVisitor {
                YouTube.player(
                    videoId,
                    null,
                    client,
                    if (client.useSignatureTimestamp) signatureTimestamp else null,
                    if (client.useWebPoTokens) poToken?.playerRequestPoToken else null,
                )
            }.getOrNull()
            if (response == null) {
                Log.i(VIDEO_LOG, "client ${client.clientName}: no answer")
                continue
            }
            // A client can answer for a different video; such an answer is never used.
            val returnedId = response.videoDetails?.videoId
            if (returnedId != null && returnedId != videoId) {
                Log.i(VIDEO_LOG, "client ${client.clientName}: answered for another video")
                continue
            }
            if (response.playabilityStatus.status != "OK") {
                val status = response.playabilityStatus
                lastReason = status.reason ?: status.status
                Log.i(VIDEO_LOG, "client ${client.clientName}: ${status.status}${status.reason?.let { " ($it)" }.orEmpty()}")
                continue
            }
            // The client's own addresses are kept when it gives them, so the headers match the
            // client that issued them. NewPipe's extraction is asked only when none are direct.
            val hasDirect = response.streamingData?.adaptiveFormats.orEmpty().any { !it.url.isNullOrEmpty() }
            val usable = if (hasDirect) response else YouTube.newPipePlayer(videoId, response) ?: response
            val streaming = usable.streamingData
            if (streaming == null) {
                Log.i(VIDEO_LOG, "client ${client.clientName}: no streams")
                continue
            }
            val answer = ClientAnswer(client, videoId, usable, streaming, poToken)
            use(answer)?.let { return it }
            refused = refused || answer.refused
        }
        if (refused) throw RefusedByMediaServer(lastReason)
        // Without a stated reason no client gave a usable answer, which a connection problem can cause.
        throw lastReason?.let { Exception(it) } ?: java.io.IOException("No playable stream")
    }

    /**
     * Spotishit: finds a picture stream of [videoId] no taller than [maxHeight] and the video's
     * own sound track, from one client so both addresses belong to the same answer. Each address
     * is checked by asking for its last two bytes with the headers the player will send, because
     * some clients' addresses serve only the opening of a file. The addresses of the first client
     * serve the whole file, so its answer is returned while the check still runs
     * ([VideoPlaybackData.served]); after a check that failed, its addresses are checked first
     * too. [startsWith] tells which of the heights the player may begin with, when that is not only
     * the tallest; their openings are read ahead. Used by the "Switch to video" option on Now Playing; the audio-only
     * [playerResponseForPlayback] is not changed by it.
     */
    suspend fun videoPlayback(
        videoId: String,
        maxHeight: Int,
        connectivityManager: ConnectivityManager,
        startsWith: (List<PictureOption>) -> List<PictureOption> = { emptyList() },
    ): Result<VideoPlaybackData> = YouTubeNetwork.reaching {
        runCatching {
            firstUsable(videoId, VIDEO_CLIENTS) { answer -> videoFrom(answer, maxHeight, connectivityManager, startsWith) }
        }
    }

    /** Spotishit: the picture and sound addresses in [answer], or null when it has none that serve the whole video. */
    private suspend fun videoFrom(
        answer: ClientAnswer,
        maxHeight: Int,
        connectivityManager: ConnectivityManager,
        startsWith: (List<PictureOption>) -> List<PictureOption>,
    ): VideoPlaybackData? {
        val name = answer.client.clientName
        val streaming = answer.streaming
        val audio = answer.sound(connectivityManager)
        val picture = pickVideoFormat(streaming.adaptiveFormats, maxHeight)
        val muxedFormat = if (audio == null || picture == null) {
            streaming.formats.orEmpty().filter { !it.isAudio && (it.height ?: 0) <= maxOf(maxHeight, 360) }
                .maxByOrNull { it.height ?: 0 }
        } else null
        val (audioFormat, videoFormat) = when {
            audio != null && picture != null -> audio to picture
            muxedFormat != null -> muxedFormat to muxedFormat
            else -> {
                Log.i(VIDEO_LOG, "client $name: no suitable formats")
                return null
            }
        }
        val muxed = audioFormat === videoFormat
        val video = answer.address(videoFormat)
        val sound = if (muxed) video else answer.address(audioFormat)
        if (video == null || sound == null) {
            Log.i(VIDEO_LOG, "client $name: no stream address")
            return null
        }
        // The other heights of the same answer, one stream per height, for the quality menu.
        val options = if (muxed) emptyList() else pictureLadder(streaming.adaptiveFormats).mapNotNull { format ->
            val address = if (format === videoFormat) video else answer.address(format)
            address?.let { PictureOption(format.height ?: 0, it.url, format, it.headers) }
        }
        // The opening of each file is read ahead, so a player starts at its position. The checks
        // follow on the sound's connection, which leaves the picture's to the player.
        startsWith(options).map { MediaAddress(it.url, it.headers) }.ifEmpty { listOf(video) }.forEach { readHead(it) }
        val soundHead = if (muxed) null else readHead(sound)
        val served = checks.async {
            soundHead?.join()
            val audioCheck = tailStatus(sound, audioFormat)
            val videoCheck = if (muxed) audioCheck else tailStatus(video, videoFormat)
            (videoCheck.served && audioCheck.served).also { whole ->
                if (!whole) Log.i(VIDEO_LOG, "client $name: end of stream refused (picture ${videoCheck.code}, sound ${audioCheck.code})")
            }
        }
        if (answer.client !== VISIONOS || visionRefused) {
            if (!served.await()) {
                answer.refused = true
                return null
            }
        } else {
            checks.launch { if (!served.await()) visionRefused = true }
        }
        val issuedBy = video.url.toHttpUrlOrNull()?.queryParameter("c") ?: name
        Log.i(VIDEO_LOG, "client $name: using ${videoFormat.qualityLabel ?: videoFormat.height} " +
            "${videoFormat.mimeType.substringBefore(';')}, muxed=$muxed, issued by $issuedBy")
        return VideoPlaybackData(
            audioUrl = sound.url,
            audioFormat = audioFormat,
            videoUrl = video.url,
            videoFormat = videoFormat,
            muxed = muxed,
            durationMs = answer.lengthMs,
            expiresInSeconds = streaming.expiresInSeconds,
            clientName = name,
            audioHeaders = sound.headers,
            videoHeaders = video.headers,
            rangeBytes = minOf(streamRangeBytesFor(video.url), streamRangeBytesFor(sound.url)),
            pictureOptions = options,
            opening = openingFrom(answer),
            served = served,
        )
    }

    /** Spotishit: whether an address of the first video client was refused since the app started. */
    @Volatile
    private var visionRefused = false

    /**
     * Spotishit: a small sound of [videoId] for reading its opening. Its address is not checked,
     * since only the start of the file is read.
     */
    suspend fun openingSound(videoId: String): Result<OpeningSound> = runCatching {
        firstUsable(videoId, SONG_CLIENTS) { answer -> openingFrom(answer) }
    }

    /** Spotishit: the smallest Opus sound of [answer], or its smallest sound of any kind. */
    private suspend fun openingFrom(answer: ClientAnswer): OpeningSound? {
        val sounds = answer.streaming.adaptiveFormats.filter { it.isAudio && it.isOriginal }
        val format = pickSongFormat(sounds.filter { it.mimeType.startsWith("audio/webm") }.ifEmpty { sounds }, lowData = true, aacOnly = false)
            ?: return null
        val address = answer.address(format) ?: return null
        return OpeningSound(address.url, address.headers, format, answer.lengthMs)
    }

    /** Spotishit: reads the opening of the file at [address] in the background and keeps it for the player. */
    private fun readHead(address: MediaAddress): Job? {
        if (!StreamHeads.announce(address.url)) return null
        return checks.launch {
            var opening: ByteArray? = null
            try {
                val request = okhttp3.Request.Builder().url(address.url).header("Range", "bytes=0-${StreamHeads.BYTES - 1}")
                    .apply { address.headers.forEach { (name, value) -> header(name, value) } }
                    .build()
                httpClient.newCall(request).execute().use { answer -> if (answer.code == 206) opening = answer.body.bytes() }
            } catch (e: Exception) {
                Log.d(VIDEO_LOG, "opening not read ahead: ${e.javaClass.simpleName}")
            } finally {
                StreamHeads.arrived(address.url, opening)
            }
        }
    }

    /**
     * Spotishit: the address for playing the sound of a YouTube upload without its picture.
     * [headers] are the request headers it expects and [rangeBytes] the largest range to ask for in
     * one request. [durationMs] is the upload's length, 0 when YouTube did not give it.
     */
    class SongPlaybackData(
        val url: String,
        val headers: Map<String, String>,
        val rangeBytes: Long,
        val format: PlayerResponse.StreamingData.Format,
        val durationMs: Long,
        val expiresInSeconds: Int,
    )

    /**
     * Spotishit: finds the sound of [videoId], small when [lowData] is set and as AAC when [aacOnly]
     * is set (for saving, because Android's media library does not list WebM audio files). Only
     * [SONG_CLIENTS] are asked, so the lookup opens no web page. The address is checked in the same
     * way as in [videoPlayback].
     */
    suspend fun songPlayback(videoId: String, lowData: Boolean, aacOnly: Boolean): Result<SongPlaybackData> =
        YouTubeNetwork.reaching { runCatching { songFrom(videoId, lowData, aacOnly) } }

    private suspend fun songFrom(videoId: String, lowData: Boolean, aacOnly: Boolean): SongPlaybackData =
        firstUsable(videoId, SONG_CLIENTS) { answer ->
            val name = answer.client.clientName
            val format = pickSongFormat(answer.streaming.adaptiveFormats, lowData, aacOnly)
            val sound = format?.let { answer.address(it) }
            if (sound == null) {
                Log.i(VIDEO_LOG, "client $name: no sound for a song")
                return@firstUsable null
            }
            val check = tailStatus(sound, format)
            if (!check.served) {
                Log.i(VIDEO_LOG, "client $name: end of the song refused (${check.code})")
                answer.refused = true
                return@firstUsable null
            }
            SongPlaybackData(
                url = sound.url,
                headers = sound.headers,
                rangeBytes = streamRangeBytesFor(sound.url),
                format = format,
                durationMs = answer.lengthMs,
                expiresInSeconds = answer.streaming.expiresInSeconds,
            )
        }

    /**
     * Spotishit: the sound-only format of a song. The highest bitrate is taken, Opus over AAC at a
     * similar one; with [lowData] the smallest that keeps [LOW_DATA_BITRATE]. [aacOnly] leaves
     * everything but AAC out.
     */
    internal fun pickSongFormat(
        formats: List<PlayerResponse.StreamingData.Format>,
        lowData: Boolean,
        aacOnly: Boolean,
    ): PlayerResponse.StreamingData.Format? {
        val sounds = formats.filter { it.isAudio && it.isOriginal && (!aacOnly || it.mimeType.startsWith("audio/mp4")) }
        return if (lowData) {
            sounds.filter { it.bitrate >= LOW_DATA_BITRATE }.ifEmpty { sounds }.minByOrNull { it.bitrate }
        } else {
            sounds.maxByOrNull { it.bitrate + if (it.mimeType.startsWith("audio/webm")) OPUS_LEAD else 0 }
        }
    }

    /**
     * Spotishit: one picture-only format per height, tallest first, chosen as [pickVideoFormat]
     * chooses (H.264, then VP9; AV1 only at a height where nothing else is offered).
     */
    internal fun pictureLadder(formats: List<PlayerResponse.StreamingData.Format>): List<PlayerResponse.StreamingData.Format> =
        formats.filter { !it.isAudio && (it.height ?: 0) > 0 && it.mimeType.startsWith("video/") }
            .map { it.height ?: 0 }
            .distinct()
            .sortedDescending()
            .mapNotNull { height -> pickVideoFormat(formats, height)?.takeIf { (it.height ?: 0) == height } }

    /**
     * Spotishit: the picture-only format to play, the tallest no taller than [maxHeight]. H.264 is
     * preferred at a height because every phone decodes it in hardware, then VP9; AV1 only when
     * nothing else is offered.
     */
    internal fun pickVideoFormat(
        formats: List<PlayerResponse.StreamingData.Format>,
        maxHeight: Int,
    ): PlayerResponse.StreamingData.Format? {
        val pictures = formats.filter { !it.isAudio && (it.height ?: 0) > 0 && it.mimeType.startsWith("video/") }
        if (pictures.isEmpty()) return null
        fun codecRank(format: PlayerResponse.StreamingData.Format): Int = when {
            "avc1" in format.mimeType -> 3
            "vp9" in format.mimeType || "vp09" in format.mimeType -> 2
            "av01" in format.mimeType -> 0
            else -> 1
        }
        val fitting = pictures.filter { (it.height ?: 0) <= maxHeight && codecRank(it) > 0 }
            .ifEmpty { pictures.filter { (it.height ?: 0) <= maxHeight } }
            .ifEmpty { listOf(pictures.minByOrNull { it.height ?: Int.MAX_VALUE }!!) }
        return fitting.maxWithOrNull(
            compareBy<PlayerResponse.StreamingData.Format>({ it.height ?: 0 }, { codecRank(it) }, { -(it.fps ?: 30) }),
        )
    }

    /** Spotishit: the outcome of asking a stream for its last bytes; [code] is -1 after a network error. */
    private class TailCheck(val code: Int, val served: Boolean)

    /**
     * Spotishit: asks [address] for the last two bytes of [format]. An address that serves only
     * the opening of a file refuses this. When the length is unknown the first two bytes are
     * asked instead. A network error accepts the address, since a slow connection can drop the
     * check while the address works; the player falls back to the song if it does not.
     */
    private fun tailStatus(
        address: MediaAddress,
        format: PlayerResponse.StreamingData.Format,
    ): TailCheck = try {
        val length = streamLength(address.url, format)
        val range = if (length != null && length > 2) "bytes=${length - 2}-${length - 1}" else "bytes=0-1"
        val request = okhttp3.Request.Builder().url(address.url).header("Range", range)
            .apply { address.headers.forEach { (name, value) -> header(name, value) } }
            .build()
        httpClient.newCall(request).execute().use { TailCheck(it.code, it.code == 206 || it.code == 200) }
    } catch (e: java.io.IOException) {
        Log.w(VIDEO_LOG, "stream check failed (${e.javaClass.simpleName}); accepting")
        TailCheck(-1, true)
    } catch (e: Exception) {
        TailCheck(-1, false)
    }

    private fun findFormat(
        playerResponse: PlayerResponse,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
    ): PlayerResponse.StreamingData.Format? {
        Timber.tag(logTag).d("Finding format with audioQuality: $audioQuality, network metered: ${connectivityManager.isActiveNetworkMetered}")

        val format = playerResponse.streamingData?.adaptiveFormats
            ?.filter { it.isAudio && it.isOriginal }
            ?.maxByOrNull {
                it.bitrate * when (audioQuality) {
                    AudioQuality.AUTO -> if (connectivityManager.isActiveNetworkMetered) -1 else 1
                    AudioQuality.HIGH -> 1
                    AudioQuality.LOW -> -1
                } + (if (it.mimeType.startsWith("audio/webm")) 10240 else 0) // prefer opus stream
            }

        if (format != null) {
            Timber.tag(logTag).d("Selected format: ${format.mimeType}, bitrate: ${format.bitrate}")
        } else {
            Timber.tag(logTag).d("No suitable audio format found")
        }

        return format
    }
    /**
     * Checks if the stream url returns a successful status.
     *
     * Why the leniency: on slow mobile networks HEAD can time out or be rejected by edge
     * CDNs (405/403/410 on HEAD while GET works). If we treat those as "failed" we skip a
     * stream that actually plays. Rules here:
     *  - 2xx → valid
     *  - 405/403/410 → treat as valid (HEAD may be restricted; ExoPlayer will GET)
     *  - IOException (timeout/reset) → treat as valid; ExoPlayer has its own retry and
     *    killing the client here just cascades us down the fallback chain for no reason
     *  - other HTTP codes (4xx/5xx) → invalid
     */
    private fun validateStatus(url: String): Boolean {
        Timber.tag(logTag).d("Validating stream URL status")
        try {
            val requestBuilder = okhttp3.Request.Builder()
                .head()
                .url(url)

            YouTube.cookie?.let { cookie ->
                requestBuilder.addHeader("Cookie", cookie)
            }

            val response = httpClient.newCall(requestBuilder.build()).execute()
            response.close()
            val code = response.code
            val accepted = response.isSuccessful || code == 405 || code == 403 || code == 410
            Timber.tag(logTag).d("Stream URL validation: code=$code accepted=$accepted")
            return accepted
        } catch (e: java.io.IOException) {
            // Network timeout / reset while HEAD-probing. The stream URL itself may still
            // be fine — let ExoPlayer attempt GET rather than burning a fallback client.
            Timber.tag(logTag).w(e, "Stream URL HEAD probe failed (IO); accepting optimistically")
            return true
        } catch (e: Exception) {
            Timber.tag(logTag).e(e, "Stream URL validation failed with exception")
            reportException(e)
        }
        return false
    }
    data class SignatureTimestampResult(
        val timestamp: Int?,
        val isAgeRestricted: Boolean
    )

    private fun getSignatureTimestampOrNull(videoId: String): SignatureTimestampResult {
        Timber.tag(logTag).d("Getting signature timestamp for videoId: $videoId")
        val result = NewPipeExtractor.getSignatureTimestamp(videoId)
        return result.fold(
            onSuccess = { timestamp ->
                Timber.tag(logTag).d("Signature timestamp obtained: $timestamp")
                SignatureTimestampResult(timestamp, isAgeRestricted = false)
            },
            onFailure = { error ->
                val isAgeRestricted = error.message?.contains("age-restricted", ignoreCase = true) == true ||
                    error.cause?.message?.contains("age-restricted", ignoreCase = true) == true
                if (isAgeRestricted) {
                    Timber.tag(logTag).d("Age-restricted content detected from NewPipe")
                    Timber.tag(TAG).i("Age-restricted detected early via NewPipe: videoId=$videoId")
                } else {
                    Timber.tag(logTag).e(error, "Failed to get signature timestamp")
                    reportException(error)
                }
                SignatureTimestampResult(null, isAgeRestricted)
            }
        )
    }

    private suspend fun findUrlOrNull(
        format: PlayerResponse.StreamingData.Format,
        videoId: String,
        playerResponse: PlayerResponse,
        skipNewPipe: Boolean = false
    ): String? {
        Timber.tag(logTag).d("Finding stream URL for format: ${format.mimeType}, videoId: $videoId, skipNewPipe: $skipNewPipe")

        // First check if format already has a URL
        if (!format.url.isNullOrEmpty()) {
            Timber.tag(logTag).d("Using URL from format directly")
            return format.url
        }

        // Try custom cipher deobfuscation for signatureCipher formats
        val signatureCipher = format.signatureCipher ?: format.cipher
        if (!signatureCipher.isNullOrEmpty()) {
            Timber.tag(logTag).d("Format has signatureCipher, using custom deobfuscation")
            val customDeobfuscatedUrl = CipherDeobfuscator.deobfuscateStreamUrl(signatureCipher, videoId)
            if (customDeobfuscatedUrl != null) {
                Timber.tag(logTag).d("Stream URL obtained via custom cipher deobfuscation")
                return customDeobfuscatedUrl
            }
            Timber.tag(logTag).d("Custom cipher deobfuscation failed")
        }

        // Skip NewPipe for age-restricted content
        if (skipNewPipe) {
            Timber.tag(logTag).d("Skipping NewPipe methods for age-restricted content")
            return null
        }

        // Try to get URL using NewPipeExtractor signature deobfuscation
        val deobfuscatedUrl = NewPipeExtractor.getStreamUrl(format, videoId)
        if (deobfuscatedUrl != null) {
            Timber.tag(logTag).d("Stream URL obtained via NewPipe deobfuscation")
            return deobfuscatedUrl
        }

        // Fallback: try to get URL from StreamInfo
        Timber.tag(logTag).d("Trying StreamInfo fallback for URL")
        val streamUrls = YouTube.getNewPipeStreamUrls(videoId)
        if (streamUrls.isNotEmpty()) {
            val streamUrl = streamUrls.find { it.first == format.itag }?.second
            if (streamUrl != null) {
                Timber.tag(logTag).d("Stream URL obtained from StreamInfo")
                return streamUrl
            }

            // If exact itag not found, try to find any audio stream. Spotishit: only for an audio
            // format, so a video format is never answered with an audio address.
            val audioStream = if (!format.isAudio) null else streamUrls.find { urlPair ->
                playerResponse.streamingData?.adaptiveFormats?.any {
                    it.itag == urlPair.first && it.isAudio
                } == true
            }?.second

            if (audioStream != null) {
                Timber.tag(logTag).d("Audio stream URL obtained from StreamInfo (different itag)")
                return audioStream
            }
        }

        Timber.tag(logTag).e("Failed to get stream URL")
        return null
    }
}
