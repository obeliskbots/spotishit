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
package com.music.spotui.update

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import com.music.spotui.stream.Lang
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The way of an update from the button to Android's installer, with what goes wrong on it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppUpdateStepsTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val folder get() = File(context.cacheDir, "update")
    private var server: ServerSocket? = null
    private var inBrowser = 0

    @Before
    fun start() {
        AppUpdate.clean(context)
        phase(AppUpdate.Phase.IDLE)
    }

    @After
    fun stop() {
        server?.close()
        phase(AppUpdate.Phase.IDLE)
    }

    private fun phase(value: AppUpdate.Phase) = ReflectionHelpers.setField(AppUpdate, "phase", value)

    /** A file of 1,000 bytes that breaks off after the first ones, once [until] is over. */
    private fun cutOff(until: CountDownLatch = CountDownLatch(0)): String {
        val socket = ServerSocket(0).also { server = it }
        thread(isDaemon = true) {
            runCatching {
                while (true) socket.accept().use { call ->
                    val asked = call.getInputStream().bufferedReader()
                    while (!asked.readLine().isNullOrEmpty()) Unit
                    call.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n".toByteArray())
                        write(ByteArray(100))
                        flush()
                    }
                    until.await()
                }
            }
        }
        return "http://127.0.0.1:${socket.localPort}/app.apk"
    }

    private fun press(version: String, link: String) = AppUpdate.press(context, AppRelease(version, link, "")) { inBrowser++ }

    private fun await(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000L
        while (!done() && System.currentTimeMillis() < end) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun aVersionOfferedMeanwhileIsLoadedToo() {
        folder.mkdirs()
        File(folder, "spotishit-8.0.0.apk").writeText("the version before")
        phase(AppUpdate.Phase.READY)
        press("9.0.0", cutOff())
        await { AppUpdate.phase == AppUpdate.Phase.IDLE }
        assertEquals("the browser is no answer to a file that was not loaded yet", 0, inBrowser)
    }

    @Test
    fun aFileThatBreaksOffLeavesNothingBehind() {
        press("9.0.0", cutOff())
        assertEquals(AppUpdate.Phase.LOADING, AppUpdate.phase)
        await { AppUpdate.phase == AppUpdate.Phase.IDLE }
        assertEquals(emptyList<File>(), folder.walk().filter(File::isFile).toList())
    }

    @Test
    fun aStoppedDownloadEndsWithoutAWord() {
        val hangs = CountDownLatch(1)
        val link = cutOff(hangs)
        press("9.0.0", link)
        await { folder.walk().any { it.length() == 100L } }
        press("9.0.0", link)
        assertEquals(AppUpdate.Phase.IDLE, AppUpdate.phase)
        val told = ArrayList<AppUpdate.Phase>()
        val card = Runnable { told += AppUpdate.phase }
        AppUpdate.listen(card)
        hangs.countDown()
        repeat(100) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
        }
        assertEquals(emptyList<AppUpdate.Phase>(), told)
        assertEquals("nothing stays in the cache", emptyList<File>(), folder.walk().filter(File::isFile).toList())
    }

    @Test
    fun aNewCardGoesOnHearingWhenTheOneBeforeLeaves() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val before = UpdateNotice.card(activity)
        val now = UpdateNotice.card(activity)
        activity.addContentView(before, android.view.ViewGroup.LayoutParams(400, 400))
        activity.addContentView(now, android.view.ViewGroup.LayoutParams(400, 400))
        (before.parent as android.view.ViewGroup).removeView(before)
        val button = ReflectionHelpers.getField<android.widget.TextView>(now, "button")
        assertEquals(Lang.t("Update"), button.text.toString())
        phase(AppUpdate.Phase.READY)
        AppUpdate.declined()
        assertEquals(Lang.t("Install"), button.text.toString())
    }

    @Test
    fun closingThePageAboutThePermissionIsANo() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = UpdateNotice.card(activity)
        activity.addContentView(card, android.view.ViewGroup.LayoutParams(400, 400))
        for ((allowed, after) in listOf(true to AppUpdate.Phase.INSTALLING, false to AppUpdate.Phase.READY)) {
            shadowOf(context.packageManager).setCanRequestPackageInstalls(allowed)
            phase(AppUpdate.Phase.INSTALLING)
            card.dispatchWindowFocusChanged(true)
            assertEquals("allowed: $allowed", after, AppUpdate.phase)
        }
    }

    @Test
    fun theBrowserOpensWithoutTheWindowOfTheCard() {
        ReflectionHelpers.setStaticField(UpdateNotice::class.java, "link", "https://example.org/app.apk")
        fun press(): WeakReference<Activity> {
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val card = UpdateNotice.card(controller.get())
            phase(AppUpdate.Phase.INSTALLING)
            ReflectionHelpers.callInstanceMethod<Any?>(card, "update")
            controller.pause().stop().destroy()
            return WeakReference(controller.get())
        }
        press()
        while (shadowOf(context).nextStartedActivity != null) Unit
        AppUpdate.refused("a rule of this phone")
        val opened = shadowOf(context).nextStartedActivity
        assertEquals("https://example.org/app.apk", opened.dataString)
        assertTrue("it needs no window of the app", opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(ReflectionHelpers.getField<Runnable?>(AppUpdate, "otherwise"))
    }

    private fun hand(content: ByteArray) {
        val file = File(folder, "new.apk").apply {
            parentFile?.mkdirs()
            writeBytes(content)
        }
        AppUpdate::class.java.getDeclaredMethod("hand", Context::class.java, File::class.java).apply { isAccessible = true }.invoke(AppUpdate, context, file)
    }

    private fun sessions(): List<Int> = context.packageManager.packageInstaller.mySessions.map { it.sessionId }

    /** The app ended while Android asked. Its copy of the file stayed until Android's own clean-up. */
    @Test
    fun whatAnEndedAppGaveToTheInstallerGoesAtTheNextStart() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = UpdateNotice.card(activity)
        activity.addContentView(card, android.view.ViewGroup.LayoutParams(400, 400))
        ReflectionHelpers.setField(AppUpdate, "returnedBefore", false)
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        hand("no archive".toByteArray())
        card.dispatchWindowFocusChanged(true)
        await { sessions().isEmpty() }
        assertEquals(emptyList<Int>(), sessions())

        hand("no archive".toByteArray())
        phase(AppUpdate.Phase.INSTALLING)
        card.dispatchWindowFocusChanged(true)
        Thread.sleep(50)
        assertEquals("the installation that goes on now is left alone", 1, sessions().size)
    }

    /** The profile only makes the new version faster. */
    @Test
    fun aFileWhoseProfileCannotBeReadIsHandedOverAlone() {
        hand("no archive".toByteArray())
        assertEquals(1, sessions().size)
    }

    @Test
    fun anInstallerThatDoesNotTakeTheProfileGetsTheFileAlone() {
        val apk = ByteArrayOutputStream()
        ZipOutputStream(apk).use { target ->
            target.putNextEntry(ZipEntry("assets/art-profile/baseline.prof"))
            target.write(ByteArray(20))
        }
        hand(apk.toByteArray())
        val before = sessions()
        ReflectionHelpers.setField(AppUpdate, "otherwise", Runnable { inBrowser++ })
        val answer = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_INVALID)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_BAD_DEX_METADATA: Error opening base.dm")
        InstallAnswer().onReceive(context, answer)
        await { sessions().size == 1 && sessions() != before }
        assertTrue("${sessions()} after $before", sessions().size == 1 && sessions() != before)
        assertEquals("no browser yet", 0, inBrowser)
        InstallAnswer().onReceive(context, answer)
        assertEquals("the file alone is refused for good", 1, inBrowser)
    }

    /** Android kept the session, with what was copied of the file, until its own clean-up. */
    @Test
    fun aFileThatCannotBeHandedOverLeavesNoSession() {
        val hand = AppUpdate::class.java.getDeclaredMethod("hand", Context::class.java, File::class.java).apply { isAccessible = true }
        val failure = runCatching { hand.invoke(AppUpdate, context, File(folder, "gone.apk")) }.exceptionOrNull()
        assertTrue("$failure", failure?.cause is java.io.IOException)
        assertEquals(emptyList<Any>(), context.packageManager.packageInstaller.mySessions)
    }
}
