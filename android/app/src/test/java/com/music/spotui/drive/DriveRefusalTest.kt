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
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.IOException
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** A song that Drive holds and does not give: the source it came from plays it instead. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DriveRefusalTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val track = "4uLU6hMCjMI75M1A2tKUQC"
    private val server = ServerSocket(0)

    private val copy = DriveCopy(
        file = "file",
        name = PlaybackCache.nameOf(PlaybackCache.extensionKey(ProviderDefaults.YOUTUBE_ID, "HIGH", "spotify:track:$track", "drive-a"))!!,
        song = DriveCopies.song(track, "Song", "Ada", "First", "", 180_000, explicit = false),
        bytes = 4_000_000L, container = "m4a", quality = "128 kbps", waitedMs = 0L, sentAt = 1_000L,
    )

    @Before
    fun setUp() {
        context.getSharedPreferences("spotishit_drive", 0).edit().clear().commit()
        DriveStore.resetForTest()
        DriveSongs.forget(context)
        DriveStore.update(context) { it.copy(connected = true) }
        DriveCopies.add(context, copy)
        DriveStreams.askAgain()
        online(context)
    }

    @After
    fun tearDown() {
        server.close()
        ReflectionHelpers.setField(Drive, "requests", null)
        ReflectionHelpers.setField(Drive, "token", null)
    }

    /** Drive as it answers every request for a song with the status [line]. */
    private fun answering(line: String) {
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    while (request.readLine()?.isNotEmpty() == true) Unit
                    client.getOutputStream().write("HTTP/1.1 $line\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val api = DriveApi(token = { "token" }, service = "http://127.0.0.1:${server.localPort}/".toHttpUrl())
        ReflectionHelpers.setField(Drive, "requests", api)
        ReflectionHelpers.setField(Drive, "token", "token")
        ReflectionHelpers.setField(Drive, "tokenAt", System.currentTimeMillis())
    }

    /** What the player is told when it reaches the part of the song that only Drive has. */
    private fun failure(): PlaybackException {
        val source = DeferredStreamDataSource("Song", { DriveStreams.open(context, copy.name.key) }, copy.bytes, {})
        val error = assertThrows(IOException::class.java) { source.open(DataSpec(Uri.parse("https://placeholder.invalid/a"))) }
        val http = generateSequence<Throwable>(error) { it.cause }.any { it is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }
        val code = if (http) PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS else PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        return PlaybackException("Source error", error, code)
    }

    /**
     * The player opens the song again, or asks its source for another address, after such a
     * failure. Any other failure takes the source of the copy for the one that failed.
     */
    private fun assertSourceMayPlay(error: PlaybackException) {
        assertFalse("taken for a fault of the source", PlaybackRecoveryPolicy.isSourceStreamFailure(error))
        assertTrue(PlaybackRecoveryPolicy.isNetworkPlaybackException(error) || PlaybackRecoveryPolicy.isRefusedAddress(error))
        assertFalse("the copy is chosen again", DriveStreams.playable(context, copy))
    }

    @Test
    fun withoutAccessTheSongGoesOnFromItsSource() {
        assertTrue(DriveStreams.playable(context, copy))
        // No Google Play services here, so there is no token.
        assertSourceMayPlay(failure())
    }

    @Test
    fun whenDriveIsBusyTheSongGoesOnFromItsSource() {
        answering("503 Service Unavailable")
        assertSourceMayPlay(failure())
    }

    @Test
    fun withTooManyRequestsTheSongGoesOnFromItsSource() {
        answering("429 Too Many Requests")
        assertSourceMayPlay(failure())
    }

    @Test
    fun aRefusedAccessTurnsToTheSource() {
        answering("401 Unauthorized")
        assertSourceMayPlay(failure())
    }

    @Test
    fun signedOutNoSongIsAskedOfDrive() {
        DriveStore.update(context) { it.copy(problem = DriveStore.Problem.SIGNED_OUT) }
        assertFalse(DriveStreams.playable(context, copy))
    }

    @Test
    fun driveIsAskedAgainAfterAWhile() {
        answering("503 Service Unavailable")
        failure()
        assertFalse(DriveStreams.playable(context, copy))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        assertTrue(DriveStreams.playable(context, copy))
    }

    @Test
    fun aTokenThatCannotBeReadIsNoWithdrawnAccess() {
        // Google Play services could not be asked, as without a connection.
        assertFalse(Drive.attempt(context, "account") { it.account() })
        assertNull(DriveStore.now(context).problem)
    }
}
