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

package com.music.spotui.plugin.host.dispatch

import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.binding.BoundPluginSession
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Downloads a song from the sources that offer downloads: asks them in order, watches the transfer
 * and keeps the first file that is accepted, or the best one. [completeIdentity] fills in the ISRC
 * and the length of a track.
 */
internal class SourceDownloads(
    private val registry: ProviderRegistry,
    private val bindingManager: PluginBindingManager,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig,
    private val ioDispatcher: CoroutineDispatcher,
    private val memory: SourceMemory,
    private val openings: SongOpenings,
    private val signIn: SignInCheck,
    private val effects: FailureEffects,
    private val turns: BackgroundTurns,
    private val patience: SourcePatience,
    private val lines: SourceLines,
    private val clockMs: () -> Long,
    private val completeIdentity: suspend (TrackDescriptor) -> TrackDescriptor,
) {
    /** See [PluginDispatcher.patientDownloads]. */
    @Volatile
    var patient: Boolean = false

    /**
     * Whether Android has named a connection since the app started. On a phone whose network it never
     * names as one with internet access, such as some tunnels, nobody waits for a connection.
     */
    @Volatile
    private var connectedBefore = false

    private fun isConnected(): Boolean = deviceConditionsProvider.current().isConnected.also { if (it) connectedBefore = true }

    private fun handshakeMs(busy: BusySources): Long = maxOf(
        timeoutConfig.downloadHandshakeTimeoutMs,
        if (busy != BusySources.LEFT_OUT) timeoutConfig.waitingDownloadHandshakeTimeoutMs else 0L,
        if (patient) PluginDispatcher.PATIENT_DOWNLOAD_HANDSHAKE_MS else 0L,
    )

    private val watchdogMs: Long
        get() = if (patient) {
            maxOf(timeoutConfig.downloadWatchdogTimeoutMs, PluginDispatcher.PATIENT_DOWNLOAD_WATCHDOG_MS)
        } else {
            timeoutConfig.downloadWatchdogTimeoutMs
        }

    /**
     * Downloads [track] into a temporary file inside [stagingDir] using ordered `DOWNLOAD`
     * providers (or [preferredProviderId] if specified), enforcing the IPC handshake and
     * resetting the download watchdog (60 s by default) on every `onProgress` callback.
     *
     * Downloads follow the same identity rules as playback. Providers in [excludedProviderIds] are
     * not asked (the caller leaves out, for example, catalog sources for a track the catalog cannot
     * play), and an external provider that served different audio for the track ([SourceMemory.isWrongTrack])
     * is skipped unless it is [preferredProviderId]. When [verify] is given, it checks each
     * finished transfer before it is returned; a non-null error discards the file and the next
     * provider is asked. Committed downloads (saved by a built-in provider itself) are not checked.
     *
     * With [rank] the request is a best-quality search: every accepted file is judged by [rank]
     * and the providers after it are asked too, keeping the best file and deleting the others,
     * until a file is the best any source can deliver ([DownloadRank.best]) or the providers that
     * return lossless audio have all been asked. Providers that do not return lossless audio are
     * asked only while no file has been accepted.
     *
     * Unless [busy] sources are left out, a better source is preferred to an earlier file: the sources
     * are asked in the groups of [downloadGroups]. When they are awaited, one that takes no more
     * requests for now, or whose server failed, is asked again after a while ([SourcePatience])
     * before a lesser group has its turn. Several songs come at the same time, as many from each source
     * as [SourceLines] lets it serve. An answer that came while the phone had no connection does
     * not count: the same source is asked again once there is one. [onStep] tells what the download
     * does meanwhile, on the thread that does it.
     *
     * A song that is asked for [alone], not as one of a list, stands in line before those of lists.
     *
     * An [earlier] file of the song, such as the copy that playing it left, is judged first when there
     * is a [rank], and the sources are only asked when one of them may have a better one.
     */
    suspend fun download(
        track: TrackDescriptor,
        stagingDir: File,
        preferredQuality: String,
        preferredProviderId: String?,
        onProgress: (DownloadProgress) -> Unit,
        excludedProviderIds: Set<String>,
        verify: (suspend (DownloadOutcome) -> PluginHostError?)?,
        rank: (suspend (DownloadOutcome) -> DownloadRank?)?,
        busy: BusySources,
        onStep: (DownloadStep) -> Unit,
        earlier: DownloadOutcome?,
        alone: Boolean,
    ): PluginHostResult<DownloadOutcome> {
        val conditions = deviceConditionsProvider.current()
        if (conditions.isConnected) connectedBefore = true
        val enrichedTrack = conditions.applyHintsTo(completeIdentity(track))
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.DOWNLOAD,
            qualityTier = preferredQuality,
            networkType = conditions.networkType,
            pinnedProviderId = preferredProviderId,
            includeCoolingDown = busy != BusySources.LEFT_OUT,
        )
        if (candidates.isEmpty()) {
            return earlier?.let { PluginHostResult.Success(it) }
                ?: PluginHostResult.Failure(PluginHostError.AllProvidersFailed("download", emptyList()))
        }

        withContext(ioDispatcher) {
            if (!stagingDir.exists()) {
                stagingDir.mkdirs()
            }
        }

        val search = Search(
            enrichedTrack, stagingDir, preferredQuality, preferredProviderId, onProgress, excludedProviderIds, verify, rank, busy, onStep, alone,
        )
        if (earlier != null && rank != null && search.offer(earlier)) return PluginHostResult.Success(earlier)
        return search.run(if (busy == BusySources.LEFT_OUT) listOf(candidates) else registry.downloadGroups(candidates, preferredQuality))
    }

    /** One download with everything it has learned from its sources so far. */
    private inner class Search(
        private val track: TrackDescriptor,
        private val stagingDir: File,
        private val quality: String,
        private val preferredId: String?,
        private val onProgress: (DownloadProgress) -> Unit,
        private val excluded: Set<String>,
        private val verify: (suspend (DownloadOutcome) -> PluginHostError?)?,
        private val rank: (suspend (DownloadOutcome) -> DownloadRank?)?,
        private val busy: BusySources,
        private val onStep: (DownloadStep) -> Unit,
        private val alone: Boolean,
    ) {
        /** Why each source gave no file, by its id; one that was asked more than once has its last reason. */
        private val refusals = LinkedHashMap<String, PluginHostError>()

        /** The sources that gave no answer about the song so far, by their ids. */
        private val silences = HashMap<String, SourcePatience.Silence>()
        private val best = BestFile()

        /** How many bytes each source had sent when its transfer last broke off. */
        private val brokeOffAt = HashMap<String, Long>()

        /** The file that is on its way or being checked. */
        private var arriving: File? = null

        /** How often the source whose turn it is was asked for the song. */
        private var requests = 0

        /** The end of the search, as soon as it is known. */
        private var result: PluginHostResult<DownloadOutcome>? = null

        /** Judges the [earlier] file. Returns whether it is the best that any source can deliver. */
        suspend fun offer(earlier: DownloadOutcome): Boolean {
            val judged = runCatching { rank?.invoke(earlier) }.getOrNull()
            best.offer(earlier, judged)
            logSources { "download for '${track.title}': the phone holds a file of ${earlier.providerId} already" }
            return judged?.best == true
        }

        suspend fun run(groups: List<List<ProviderCandidate>>): PluginHostResult<DownloadOutcome> {
            try {
                for (group in groups) {
                    // A song that has its file asks nobody else.
                    if (best.file != null && group.none(registry::returnsLossless)) continue
                    var open = group
                    while (open.isNotEmpty()) {
                        val silent = askAll(open)
                        result?.let { return it }
                        open = if (best.enough) emptyList() else untilOneIsReady(silent)
                    }
                }
            } catch (cancel: CancellationException) {
                arriving?.delete()
                best.discard()
                throw cancel
            }
            best.file?.let { return PluginHostResult.Success(it) }
            return PluginHostResult.Failure(
                PluginHostError.AllProvidersFailed("download", refusals.map { (id, error) -> ProviderAttemptError(id, error) }),
            )
        }

        /**
         * Asks the sources in [open] one after the other until one ends the search. One where songs stand in
         * line because it is taken slowly comes after the others. Returns those that gave no answer.
         */
        private suspend fun askAll(open: List<ProviderCandidate>): List<ProviderCandidate> {
            val silent = ArrayList<ProviderCandidate>()
            val inTurn = if (busy == BusySources.LEFT_OUT) open else open.sortedBy(lines::congested)
            for (candidate in inTurn) {
                val earlier = best.file
                if (candidate.id in excluded) {
                    log(candidate, "left out for this track")
                    continue
                }
                if (earlier != null && !registry.returnsLossless(candidate)) {
                    log(candidate, "not asked: a lossless source already sent a file")
                    result = PluginHostResult.Success(earlier)
                    break
                }
                if (candidate is ProviderCandidate.External && candidate.id != preferredId &&
                    memory.isWrongTrack(candidate.id, track)
                ) {
                    log(candidate, "skipped: it served different audio for this track")
                    continue
                }
                requests = 0
                val error = lines.inLine(candidate, { leftMs, slow -> standing(candidate, leftMs, slow) }, alone) { answerOf(candidate) }
                if (error is PluginHostError.Cancelled) break
                val silence = error?.let(SourceFailures::silenceOf)
                if (silence == null) {
                    patience.answered(candidate.id)
                } else if (isConnected()) {
                    // Without a connection the source is not the one that failed.
                    val refused = silence == SourceFailures.Silence.BUSY
                    silences[candidate.id] = patience.silent(candidate.id, refused, silences[candidate.id], asked = requests > 0)
                    silent += candidate
                }
                if (result != null) break
            }
            return silent
        }

        /** Tells that the song stands in line at [candidate], for another [leftMs] when that is known. */
        private fun standing(candidate: ProviderCandidate, leftMs: Long?, slow: Boolean) = onStep(
            if (leftMs == null) DownloadStep.InLine(candidate.id.takeIf { slow })
            else DownloadStep.Waiting(candidate.id, System.currentTimeMillis() + leftMs),
        )

        /**
         * Asks [candidate] for the song and returns why it gave no file, or null when it gave one. What
         * it says while the phone has no connection tells nothing about the source or the song, also
         * when it says that it has no such song, so it is asked again then.
         */
        private suspend fun answerOf(candidate: ProviderCandidate): PluginHostError? {
            while (true) {
                val error = resting(candidate) ?: ask(candidate) ?: return null
                if (error is PluginHostError.Cancelled || !connectionReturned()) return error
                log(candidate, "asked again now that the phone is connected")
            }
        }

        /** Waits for a connection that the phone has lost. False when it has one already, or when none came. */
        private suspend fun connectionReturned(): Boolean {
            if (busy == BusySources.LEFT_OUT || isConnected() || !connectedBefore) return false
            onStep(DownloadStep.Offline)
            return withTimeoutOrNull(patience.limits.offlineMs) { deviceConditionsProvider.conditions.first { it.isConnected } } != null
        }

        /**
         * The rate limit that [candidate] has yet to wait out, as its own report of it, or null when it
         * can be asked. One that the listener chose is asked anyway when that takes too long to wait for.
         */
        private fun resting(candidate: ProviderCandidate): PluginHostError? {
            val left = if (busy == BusySources.LEFT_OUT) 0L else registry.rateLimitRemainingMs(candidate.id)
            if (left <= 0L || candidate.id == preferredId && !patience.outlasts(left)) return null
            return reported(candidate.id, PluginContract.ErrorCode.ERROR_RATE_LIMITED, "Rate limit reached", left)
                .also { refused(candidate, it) }
        }

        /**
         * Asks [candidate] for the song, in turn with the other background work when nobody waits for it.
         * Returns why it gave no file, or null when it gave one.
         */
        private suspend fun ask(candidate: ProviderCandidate): PluginHostError? {
            if (busy == BusySources.REPORTED) turns.awaitTurn(candidate.id)
            onStep(DownloadStep.Asking(candidate.id, ProviderDefaults.isLosslessTier(quality) && registry.returnsLossless(candidate)))
            val requestId = UUID.randomUUID().toString()
            val stagingFile = File(stagingDir, "dl-$requestId.part").also { arriving = it }
            val attempt = Attempt(candidate, requestId, track, quality, stagingFile, onProgress, handshakeMs(busy), best.outweighsBytes)
            requests++
            val answer = openings.downloading(candidate.id) { attempt.run() }
            if (attempt.outweighed) {
                log(candidate, "stopped: its file cannot be better than the earlier one")
                stagingFile.delete()
                return null
            }
            return when (answer) {
                is PluginHostResult.Success -> {
                    lines.answered(candidate)
                    judge(candidate, answer.value, stagingFile)
                }
                is PluginHostResult.Failure -> {
                    val received = stagingFile.length()
                    stagingFile.delete()
                    val error = if (received > 0L && brokeOffAt.put(candidate.id, received) == received) {
                        // The file will not get any further the next time either, so the source has none to offer.
                        log(candidate, "broke off at the same place again: ${answer.error}")
                        reported(candidate.id, PluginContract.ErrorCode.ERROR_NOT_FOUND, "The file of this song is not complete")
                    } else {
                        answer.error
                    }
                    when (SourceFailures.silenceOf(error)) {
                        SourceFailures.Silence.BUSY -> lines.refused(candidate)
                        null -> if (error !is PluginHostError.Cancelled) lines.answered(candidate)
                        else -> Unit
                    }
                    refused(candidate, error)
                    effects.handle(candidate, error, track.spotishitTrackId)
                    if (error is PluginHostError.Cancelled) {
                        best.discard()
                        result = answer
                    }
                    error
                }
            }
        }

        /**
         * Checks and ranks the [file] of [candidate], which ends the search when nothing better can
         * come. Returns why it is not used, or null.
         */
        private suspend fun judge(candidate: ProviderCandidate, file: DownloadOutcome, stagingFile: File): PluginHostError? {
            val rejection = if (verify != null && !file.committed) verify(file) else null
            if (rejection != null) {
                stagingFile.delete()
                file.stagingFile?.delete()
                refused(candidate, rejection)
                return rejection
            }
            if (rank == null || file.committed) {
                best.discard()
                result = PluginHostResult.Success(file)
                return null
            }
            val judged = runCatching { rank(file) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (!best.offer(file, judged)) {
                log(candidate, "kept the earlier file (score ${judged?.score} is not higher)")
                return null
            }
            log(candidate, "best file so far (score ${judged?.score})")
            if (judged?.best == true) {
                log(candidate, "the highest quality; the search stops here")
                result = PluginHostResult.Success(file)
            }
            return null
        }

        private fun refused(candidate: ProviderCandidate, error: PluginHostError) {
            log(candidate, "no file: $error")
            refusals[candidate.id] = error
            onStep(DownloadStep.Refused(candidate.id, error))
        }

        /**
         * Waits until the first of the sources [silent] can be asked again. Returns those that are
         * still waited for, or none when there is no source or no connection to wait for.
         */
        private suspend fun untilOneIsReady(silent: List<ProviderCandidate>): List<ProviderCandidate> {
            if (busy != BusySources.AWAITED || silent.isEmpty() || !isConnected()) return emptyList()
            val tries = silent.mapNotNull { candidate -> patience.nextTryMs(candidate.id, silences.getValue(candidate.id))?.let { candidate to it } }
            val (first, atMs) = tries.minByOrNull { it.second } ?: return emptyList()
            val left = (atMs - clockMs()).coerceAtLeast(1L)
            log(first, "gave no answer; asked again in ${left / 1000} s")
            onStep(DownloadStep.Waiting(first.id, System.currentTimeMillis() + left))
            delay(left)
            return tries.map { it.first }
        }

        private fun log(candidate: ProviderCandidate, what: String) =
            logSources { "download ${candidate.id} for '${track.title}': $what" }
    }

    /** The best file that a search for the best quality has received so far. */
    private class BestFile {
        var file: DownloadOutcome? = null
            private set
        private var score = Long.MIN_VALUE

        /** Whether the file is good enough that no source is waited for. */
        var enough = false
            private set

        /** See [DownloadRank.outweighsBytes]. */
        var outweighsBytes = 0L
            private set

        /** Keeps [offered] when it ranks higher than the earlier file, and deletes the other one. A file that could not be [judged] ranks last. */
        fun offer(offered: DownloadOutcome, judged: DownloadRank?): Boolean {
            val offeredScore = judged?.score ?: (Long.MIN_VALUE + 1)
            if (file != null && offeredScore <= score) {
                offered.stagingFile?.delete()
                return false
            }
            discard()
            file = offered
            score = offeredScore
            enough = judged?.enough == true
            outweighsBytes = judged?.outweighsBytes ?: 0L
            return true
        }

        fun discard() {
            file?.stagingFile?.delete()
        }
    }

    /** One download of [track] from [candidate] into [stagingFile], which is stopped when the file has [outweighsBytes] or less. */
    private inner class Attempt(
        private val candidate: ProviderCandidate,
        private val requestId: String,
        private val track: TrackDescriptor,
        private val preferredQuality: String,
        private val stagingFile: File,
        private val onProgress: (DownloadProgress) -> Unit,
        private val handshakeMs: Long,
        private val outweighsBytes: Long,
    ) {
        /**
         * Set once the start request is being sent, so a failure or cancellation after that point
         * also asks the extension to stop the job.
         */
        private val startSent = AtomicBoolean(false)

        /** Set when this attempt ends without the download; later callbacks are then ignored. */
        private val abandoned = AtomicBoolean(false)

        private val completion = CompletableDeferred<PluginHostResult<AudioMetadata>>()
        /** On [monotonicMs], so a corrected clock neither stops a running transfer nor hides a stalled one. */
        private val lastActivityMs = AtomicLong(0L)

        /** Stops watching the process that writes the file; set while the transfer runs. */
        private val unwatch = AtomicReference<(() -> Unit)?>(null)

        /** Whether the transfer was stopped because its file could not be better than the earlier one. */
        @Volatile
        var outweighed = false
            private set

        suspend fun run(): PluginHostResult<DownloadOutcome> {
            val settled = when (candidate) {
                is ProviderCandidate.External -> signIn.refusal(candidate)
                is ProviderCandidate.BuiltIn -> claimed(candidate)
            }
            if (settled != null) return settled
            var hostFd: ParcelFileDescriptor? = null
            // The extension writes the file after startDownload has returned and reports progress
            // through callbacks, which are not calls into it. The lease keeps its session (and so the
            // download) from being closed as idle until the download has finished, failed or stopped.
            val downloadLease = (candidate as? ProviderCandidate.External)?.let { bindingManager.holdLease(it.id) }
            try {
                refusal()?.let { return it }
                hostFd = withContext(ioDispatcher) {
                    ParcelFileDescriptor.open(
                        stagingFile,
                        ParcelFileDescriptor.MODE_READ_WRITE or
                            ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE,
                    )
                }
                lastActivityMs.set(monotonicMs())
                val handshake = start(hostFd)
                if (handshake is PluginHostResult.Failure) {
                    // A start that was never sent needs no cancellation. One that was sent may have
                    // been accepted, so the job is asked to stop by its request id.
                    abandon()
                    return handshake
                }
                return finishedFile().also { if (outweighed) abandon() }
            } catch (cancel: CancellationException) {
                // The cancellation is sent outside the cancelled coroutine, which could not make the
                // call itself.
                abandon()
                throw cancel
            } finally {
                // Callbacks that arrive after this point belong to an abandoned attempt and are ignored.
                abandoned.set(true)
                unwatch.getAndSet(null)?.invoke()
                try {
                    hostFd?.close()
                } catch (_: IOException) {
                }
                downloadLease?.close()
            }
        }

        /** The result when [builtIn] saves the song itself, or null when it leaves that to the host. */
        private suspend fun claimed(builtIn: ProviderCandidate.BuiltIn): PluginHostResult<DownloadOutcome>? =
            when (val claimed = builtIn.provider.downloadClaimed(track)) {
                null -> null
                is PluginHostResult.Success -> if (claimed.value) {
                    PluginHostResult.Success(
                        DownloadOutcome(requestId, builtIn.id, null, AudioMetadata(), committed = true),
                    )
                } else {
                    PluginHostResult.Failure(
                        reported(
                            builtIn.id,
                            PluginContract.ErrorCode.ERROR_UNKNOWN,
                            "${builtIn.displayName} did not commit the download",
                        ),
                    )
                }
                is PluginHostResult.Failure -> claimed
            }

        /** Asks whether the source can save the song; returns its refusal, or null when it can. */
        private suspend fun refusal(): PluginHostResult.Failure? {
            val answer = when (candidate) {
                is ProviderCandidate.BuiltIn -> PluginHostResult.Success(candidate.provider.canDownload(track))
                is ProviderCandidate.External -> bindingManager.execute(
                    plugin = candidate.plugin,
                    operationName = "canDownload",
                    timeoutMs = handshakeMs,
                ) { session ->
                    withPart(candidate.id, PluginContract.Capability.CAP_DOWNLOAD, session.downloadProvider) {
                        PluginHostResult.Success(it.canDownload(track))
                    }
                }
            }
            if (answer is PluginHostResult.Failure) return answer
            if ((answer as PluginHostResult.Success).value) return null
            return PluginHostResult.Failure(
                reported(
                    candidate.id,
                    PluginContract.ErrorCode.ERROR_NOT_FOUND,
                    "Track cannot be downloaded by ${candidate.id}",
                ),
            )
        }

        /** Asks the source to write the song into [targetFd]; its [callback] tells how that goes on. */
        private suspend fun start(targetFd: ParcelFileDescriptor): PluginHostResult<Unit> {
            val callback = callback()
            val request = DownloadRequest(
                requestId = requestId,
                track = track,
                targetFd = targetFd,
                preferredQuality = preferredQuality,
            )
            return when (candidate) {
                is ProviderCandidate.BuiltIn -> {
                    startSent.set(true)
                    candidate.provider.startDownload(request, callback)
                }
                is ProviderCandidate.External -> bindingManager.execute(
                    plugin = candidate.plugin,
                    operationName = "startDownload",
                    timeoutMs = handshakeMs,
                ) { session ->
                    withPart(candidate.id, PluginContract.Capability.CAP_DOWNLOAD, session.downloadProvider) { dl ->
                        startSent.set(true)
                        endWithProcess(session)
                        dl.startDownload(request, callback)
                        // The host may have stopped waiting while the extension accepted the request;
                        // the job is then stopped here, on the same session, after it has been
                        // accepted, so a cancellation sent earlier by the host cannot arrive first.
                        if (abandoned.get()) runCatching { dl.cancelDownload(requestId) }
                        PluginHostResult.Success(Unit)
                    }
                }
            }
        }

        /** Ends the transfer as soon as the process of [session] ends, which reports nothing any more. */
        private fun endWithProcess(session: BoundPluginSession) {
            val watcher = IBinder.DeathRecipient {
                completion.complete(PluginHostResult.Failure(PluginHostError.RemoteDead(candidate.id)))
            }
            session.handle.linkToDeath(watcher)
            unwatch.set { session.handle.unlinkToDeath(watcher) }
        }

        private fun callback(): IDownloadCallback = object : IDownloadCallback.Stub() {
            override fun onProgress(id: String?, bytesWritten: Long, totalBytes: Long) {
                if (abandoned.get()) return
                if (id == null || id == requestId) {
                    lastActivityMs.set(monotonicMs())
                    if (totalBytes in 1L..outweighsBytes) {
                        // Set first, because whoever waits for the end looks at it at once.
                        if (!completion.isCompleted) outweighed = true
                        completion.complete(PluginHostResult.Failure(PluginHostError.Cancelled("download")))
                        return
                    }
                    onProgress(DownloadProgress(requestId, candidate.id, bytesWritten, totalBytes))
                }
            }

            override fun onCompleted(id: String?, metadata: AudioMetadata?) {
                if (abandoned.get()) return
                if (id == null || id == requestId) {
                    completion.complete(PluginHostResult.Success(metadata ?: AudioMetadata()))
                }
            }

            override fun onFailed(id: String?, error: PluginError?) {
                if (abandoned.get()) return
                if (id == null || id == requestId) {
                    val err = error ?: PluginError(
                        code = PluginContract.ErrorCode.ERROR_UNKNOWN,
                        message = "Download failed",
                    )
                    completion.complete(
                        PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err)),
                    )
                }
            }
        }

        /** Waits for the end of the transfer, and stops it when it makes no progress for [watchdogMs]. */
        private suspend fun finishedFile(): PluginHostResult<DownloadOutcome> {
            val watchdogMs = watchdogMs.coerceAtLeast(1L)
            while (!completion.isCompleted) {
                val elapsedSinceProgress = monotonicMs() - lastActivityMs.get()
                val remainingMs = (watchdogMs - elapsedSinceProgress).coerceAtLeast(1L)
                val finished = withTimeoutOrNull(remainingMs) {
                    completion.await()
                }
                if (finished != null) return outcome(finished)
                if (monotonicMs() - lastActivityMs.get() >= watchdogMs) {
                    cancelRemote()
                    return PluginHostResult.Failure(
                        PluginHostError.Timeout(candidate.id, "downloadWatchdog", watchdogMs),
                    )
                }
            }
            return outcome(completion.await())
        }

        private fun outcome(finished: PluginHostResult<AudioMetadata>): PluginHostResult<DownloadOutcome> =
            finished.map { DownloadOutcome(requestId, candidate.id, stagingFile, it) }

        /** Ends this attempt, and asks the source to stop the job when it was asked to start it. */
        private suspend fun abandon() {
            abandoned.set(true)
            if (startSent.get()) withContext(NonCancellable) { cancelRemoteQuietly() }
        }

        private suspend fun cancelRemote() {
            when (candidate) {
                is ProviderCandidate.BuiltIn -> candidate.provider.cancelDownload(requestId)
                is ProviderCandidate.External -> bindingManager.execute(
                    plugin = candidate.plugin,
                    operationName = "cancelDownload",
                    timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
                ) { session ->
                    session.downloadProvider?.cancelDownload(requestId)
                    PluginHostResult.Success(Unit)
                }
            }
        }

        private suspend fun cancelRemoteQuietly() {
            try {
                withTimeoutOrNull(timeoutConfig.settingsOperationTimeoutMs) {
                    cancelRemote()
                }
            } catch (_: Throwable) {
            }
        }
    }
}
