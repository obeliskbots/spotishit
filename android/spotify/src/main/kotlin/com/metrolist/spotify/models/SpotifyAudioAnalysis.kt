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

package com.metrolist.spotify.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Audio analysis of one track, as returned by the Web API `audio-analysis` endpoint. A field that
 * is missing from the response takes its default: the default track values, or an empty list.
 */
@Serializable
data class SpotifyAudioAnalysis(
    val track: SpotifyAnalysisTrack = SpotifyAnalysisTrack(),
    val bars: List<SpotifyAnalysisInterval> = emptyList(),
    val beats: List<SpotifyAnalysisInterval> = emptyList(),
    val sections: List<SpotifyAnalysisSection> = emptyList(),
    val segments: List<SpotifyAnalysisSegment> = emptyList(),
    val tatums: List<SpotifyAnalysisInterval> = emptyList(),
)

/** Track-level values from an audio analysis. Times are in seconds, loudness in dB. */
@Serializable
data class SpotifyAnalysisTrack(
    val duration: Float = 0f,
    val loudness: Float = -60f,
    val tempo: Float = 0f,
    @SerialName("tempo_confidence") val tempoConfidence: Float = 0f,
    @SerialName("time_signature") val timeSignature: Int = 4,
    @SerialName("end_of_fade_in") val endOfFadeIn: Float = 0f,
    @SerialName("start_of_fade_out") val startOfFadeOut: Float = 0f,
)

/** A bar, beat or tatum: a start time, a duration and a confidence value, in seconds. */
@Serializable
data class SpotifyAnalysisInterval(
    val start: Float = 0f,
    val duration: Float = 0f,
    val confidence: Float = 0f,
)

/** A section of the track with its own tempo, key, mode and meter. */
@Serializable
data class SpotifyAnalysisSection(
    val start: Float = 0f,
    val duration: Float = 0f,
    val confidence: Float = 0f,
    val loudness: Float = -60f,
    val tempo: Float = 0f,
    @SerialName("tempo_confidence") val tempoConfidence: Float = 0f,
    val key: Int = -1,
    val mode: Int = -1,
    @SerialName("time_signature") val timeSignature: Int = 4,
)

/** A short segment with loudness envelope and timbre and pitch vectors. */
@Serializable
data class SpotifyAnalysisSegment(
    val start: Float = 0f,
    val duration: Float = 0f,
    val confidence: Float = 0f,
    @SerialName("loudness_start") val loudnessStart: Float = -60f,
    @SerialName("loudness_max") val loudnessMax: Float = -60f,
    @SerialName("loudness_max_time") val loudnessMaxTime: Float = 0f,
    @SerialName("loudness_end") val loudnessEnd: Float = -60f,
    val pitches: List<Float> = emptyList(),
    val timbre: List<Float> = emptyList(),
)
