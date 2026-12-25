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

package com.music.spotui.di

import android.app.Application
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.update.ConnectivitySnapshot
import com.music.spotui.update.NetworkNotice
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock

/**
 * A song of a library extension whose address expired, as those of NetEase do after 20 minutes of
 * pause: its extension is asked for a new address, since no other source knows the song.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExpiredLibraryAddressTest {
    private val query = "server:com.example.library/1"
    private val token = 8_200_000_000L
    private val item = MediaItem.Builder().setUri(Uri.parse("https://media.invalid/a")).setMediaId("a").build()
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
        when (method.name) {
            "getCurrentMediaItem" -> item
            "getPlayWhenReady" -> true
            "getCurrentPosition" -> 30_000L
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 1f
                else -> null
            }
        }
    } as ExoPlayer

    @Before
    fun setUp() {
        SongPlayer.appCtx = RuntimeEnvironment.getApplication()
        field("player").set(null, player)
        field("currentRequest").set(null, query)
        field("currentRequestToken").setLong(null, token)
        field("userPausedRequestToken").setLong(null, -1L)
        field("resolvedNativeRequest").set(null, token to item.mediaId)
        field("pluginStreamQuery").set(null, null)
        field("refreshedStreamToken").setLong(null, -1L)
        connection(ConnectivitySnapshot(true, true, true, false, 50_000, false))
    }

    @After
    fun tearDown() {
        SongPlayer.stop()
        shadowOf(Looper.getMainLooper()).idle()
        // The song could not play in the end; other tests in this process start without that state.
        for (name in listOf("holdingFailedTrack", "awaitingStart", "networkRecoveryActive")) field(name).setBoolean(null, false)
        (field("notices").get(SongPlayer) as FailureNotices).serverFailure = null
        field("player").set(null, null)
        field("currentRequest").set(null, "")
        SongPlayer.appCtx = null
        connection(null)
    }

    @Test
    fun itsExtensionIsAskedForANewAddress() {
        assertTrue("the song was given up", asksTheExtension())
    }

    @Test
    fun anAddressThatServedForAWhileIsRenewedAgain() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        renewed(minutesAgo = 25)
        assertTrue("the song was given up at its second long pause", asksTheExtension())
    }

    @Test
    fun anAddressRefusedRightAfterItsRenewalIsNotRenewedAgain() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        renewed(minutesAgo = 1)
        assertFalse(asksTheExtension(tries = 15))
    }

    private fun renewed(minutesAgo: Long) {
        field("refreshedStreamToken").setLong(null, token)
        field("streamRefreshedAtMs").setLong(null, SystemClock.elapsedRealtime() - Duration.ofMinutes(minutesAgo).toMillis())
    }

    /** Whether a refused address makes the player ask the song's extension for a new one. */
    private fun asksTheExtension(tries: Int = 100): Boolean {
        val refused = InvalidResponseCodeException(403, null, null, emptyMap(), DataSpec(item.localConfiguration!!.uri), ByteArray(0))
        listener().onPlayerError(PlaybackException("refused", refused, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        // No extension runs in this test, so the question ends with a note in the log.
        repeat(tries) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ShadowLog.getLogs().any { it.msg.startsWith("server song not playable") }) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun connection(now: ConnectivitySnapshot?) =
        NetworkNotice::class.java.getDeclaredField("lastSnapshot").apply { isAccessible = true }.set(null, now)

    private fun listener(): Player.Listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
        .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }.newInstance(player) as Player.Listener

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}
