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
package com.music.spotui.wear.recognize

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.music.spotui.wear.PhoneLink
import com.music.spotui.wear.R
import com.music.spotui.wear.shared.RecognitionSignature
import com.music.spotui.wear.shared.WearProtocol
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A song the phone's recognition request found. */
data class Recognized(
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val isrc: String,
    /** A small JPEG of the cover the phone fetched, or null. */
    val cover: ByteArray?,
)

/**
 * Recognizes the music playing near the watch.
 *
 * The watch records its microphone at 16 kHz and turns the sound into a fingerprint
 * ([RecognitionSignature]) on the watch; only the fingerprint, not the recording, goes to the
 * phone, which asks the recognition service. It asks after 5, 9 and 12 seconds of sound and stops
 * at the first match.
 */
object Recognizer {
    private const val TAG = "SpotishitWear"
    private val ATTEMPTS_MS = intArrayOf(5_000, 9_000, 12_000)

    sealed interface Outcome {
        data class Match(val song: Recognized) : Outcome
        data object NoMatch : Outcome
        data class Failed(val reason: String) : Outcome
    }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Listens and asks until a match or the last attempt. [level] gets the microphone's loudness
     * (0-1) about 20 times a second, and [phase] gets "listening" or "searching".
     */
    @SuppressLint("MissingPermission")
    suspend fun recognize(context: Context, level: (Float) -> Unit, phase: (String) -> Unit): Outcome = withContext(Dispatchers.IO) {
        if (!hasPermission(context)) return@withContext Outcome.Failed(context.getString(R.string.microphone_not_allowed))
        val rate = RecognitionSignature.SAMPLE_RATE
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return@withContext Outcome.Failed(context.getString(R.string.microphone_not_available))
        val record = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, rate))
        }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            return@withContext Outcome.Failed(context.getString(R.string.microphone_not_available))
        }
        val heard = RecognitionSignature.Listening()
        var attempt = 0
        var lastFailure: Outcome = Outcome.NoMatch
        try {
            record.startRecording()
            phase("listening")
            val chunk = ShortArray(rate / 20)
            while (currentCoroutineContext().isActive && attempt < ATTEMPTS_MS.size) {
                val n = record.read(chunk, 0, chunk.size)
                // Another app took the microphone, or its service ended: no sound will come any more.
                if (n < 0) return@withContext Outcome.Failed(context.getString(R.string.microphone_not_available))
                heard.add(chunk, n)
                var peak = 0
                for (i in 0 until n) peak = maxOf(peak, abs(chunk[i].toInt()))
                level(peak / 32768f)
                if (heard.durationMs >= ATTEMPTS_MS[attempt]) {
                    attempt++
                    // Nothing is asked after the last attempt, so the microphone has heard enough.
                    if (attempt == ATTEMPTS_MS.size) record.stop()
                    phase("searching")
                    val outcome = ask(context, heard.signature())
                    if (outcome is Outcome.Match) return@withContext outcome
                    lastFailure = outcome
                    if (outcome is Outcome.Failed) return@withContext outcome
                    phase("listening")
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        lastFailure
    }

    private suspend fun ask(context: Context, signature: RecognitionSignature): Outcome {
        val request = JSONObject()
            .put("kind", WearProtocol.Request.RECOGNIZE)
            .put("uri", signature.uri())
            .put("samplems", signature.durationMs)
        val reply = PhoneLink.request(context, request) ?: return Outcome.Failed(context.getString(R.string.phone_no_answer))
        Log.i(TAG, "Recognition reply: match=${reply.optBoolean("match")} error=${reply.optString("error")}")
        reply.optString("error").takeIf { it.isNotEmpty() }?.let { return Outcome.Failed(it) }
        if (!reply.optBoolean("match")) return Outcome.NoMatch
        return Outcome.Match(
            Recognized(
                title = reply.optString("title"),
                artist = reply.optString("artist"),
                album = reply.optString("album"),
                coverUrl = reply.optString("cover"),
                isrc = reply.optString("isrc"),
                cover = reply.optString("coverJpeg").takeIf { it.isNotEmpty() }?.let {
                    runCatching { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }.getOrNull()
                },
            ),
        )
    }
}
