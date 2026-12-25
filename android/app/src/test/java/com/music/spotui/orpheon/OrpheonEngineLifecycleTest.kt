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
package com.music.spotui.orpheon

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Checks how the Orpheon engine runs a script's start-up code and answers: lookup instances do
 * not change state the main instance owns, the `online` event reaches the script once, array
 * answers from `download-source` reach the download path, the host lists the `results` feature
 * that lets scripts answer with an outcome, instances of one extension share compiled code but
 * not variables, and the input of a script's last regular expression is not kept between calls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonEngineLifecycleTest {

    private lateinit var app: Application
    private lateinit var folder: File
    private val engines = mutableListOf<OrpheonEngine>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        folder = Files.createTempDirectory("orpheon-lifecycle").toFile()
        // Report a network with internet access, so `online` events are delivered.
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    @After
    fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        folder.deleteRecursively()
    }

    @Test
    fun lookupInstanceLeavesStartupStateToTheMainInstance() {
        val pkg = writePackage(
            """
            myspoti.storage.remove('pending');
            myspoti.storage.set('boots', (myspoti.storage.get('boots') || 0) + 1);
            myspoti.provide('audio-source', function (input) {
              if (input.title === 'set-pending') { myspoti.storage.set('pending', 'page-1'); return null; }
              if (input.title === 'write-later') { myspoti.storage.set('later', true); return null; }
              return { url: 'https://example.com/a.flac', pending: myspoti.storage.get('pending'),
                boots: myspoti.storage.get('boots'), later: myspoti.storage.get('later') === true };
            });
            """,
        )
        val main = engine(pkg)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        main.callHook("audio-source", mapOf("title" to "set-pending"), 5_000L)

        val lookup = engine(pkg, lookupOnly = true)
        assertTrue(lookup.ensureLoadedBlocking(5_000L))
        val seen = lookup.callHook("audio-source", mapOf("title" to "read"), 5_000L)
        assertEquals("the lookup instance's start-up code kept the pending value", "page-1", seen?.get("pending"))
        assertEquals("the lookup instance's start-up write was left out", 1L, (seen?.get("boots") as Number).toLong())

        // Writes made while answering a lookup are kept.
        lookup.callHook("audio-source", mapOf("title" to "write-later"), 5_000L)
        val after = main.callHook("audio-source", mapOf("title" to "read"), 5_000L)
        assertEquals(true, after?.get("later"))
        assertEquals("page-1", after?.get("pending"))
    }

    @Test
    fun savedValuesAreReplacedByACompleteFile() {
        val pkg = writePackage(
            """
            myspoti.provide('audio-source', function (input) {
              myspoti.storage.set(input.title, 'saved');
              return null;
            });
            """,
        )
        val main = engine(pkg)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        main.callHook("audio-source", mapOf("title" to "first"), 5_000L)
        val file = File(app.filesDir, "orpheon-data/${pkg.manifest.id}/storage.json")
        val before = file.readText()

        // A second name for the stored file shows whether it is written over in place, which would
        // leave a cut-off file when the process ends or the storage runs full during the write.
        val sameFile = Files.createLink(folder.toPath().resolve("storage-link.json"), file.toPath())
        main.callHook("audio-source", mapOf("title" to "second"), 5_000L)
        assertTrue(file.readText().contains("second"))
        assertEquals(before, sameFile.toFile().readText())
    }

    @Test
    fun onlineEventReachesTheMainInstanceOnceAfterAStartupRequest() {
        val pkg = writePackage(
            """
            var onlineCount = 0;
            myspoti.on('online', function () { onlineCount++; });
            myspoti.provide('audio-source', function () {
              return { url: 'https://example.com/a.flac', online: onlineCount };
            });
            // Start-up code asks for the event, as scripts with a start-up check do.
            myspoti.work.whenOnline();
            """,
        )
        val main = engine(pkg)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        // A background call runs after the queued events.
        val answer = main.callHook(
            "audio-source",
            emptyMap(),
            5_000L,
            priority = OrpheonEngine.PRIORITY_PREFETCH,
        )
        assertEquals(1L, (answer?.get("online") as Number).toLong())
    }

    @Test
    fun onlineEventIsSentOnceWhenTheScriptOnlyListens() {
        val pkg = writePackage(
            """
            var onlineCount = 0;
            myspoti.on('online', function () { onlineCount++; });
            myspoti.provide('audio-source', function () {
              return { url: 'https://example.com/a.flac', online: onlineCount };
            });
            """,
        )
        val main = engine(pkg)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        val answer = main.callHook(
            "audio-source",
            emptyMap(),
            5_000L,
            priority = OrpheonEngine.PRIORITY_PREFETCH,
        )
        assertEquals(1L, (answer?.get("online") as Number).toLong())
    }

    @Test
    fun lookupInstanceReceivesNoEventsAndCannotOpenSignInPages() {
        val pkg = writePackage(
            """
            var onlineCount = 0;
            myspoti.on('online', function () { onlineCount++; });
            myspoti.work.whenOnline();
            myspoti.provide('audio-source', function () {
              var error = '';
              try { myspoti.auth.open({ url: 'https://example.com/check', callback: 'testext://done' }); }
              catch (e) { error = String(e && e.message || e); }
              return { url: 'https://example.com/a.flac', online: onlineCount, authError: error };
            });
            """,
        )
        val lookup = engine(pkg, lookupOnly = true)
        assertTrue(lookup.ensureLoadedBlocking(5_000L))
        lookup.emit("online", emptyMap())
        val answer = lookup.callHook(
            "audio-source",
            emptyMap(),
            5_000L,
            priority = OrpheonEngine.PRIORITY_PREFETCH,
        )
        assertEquals(0L, (answer?.get("online") as Number).toLong())
        assertTrue(
            "auth.open is refused on a lookup instance",
            (answer?.get("authError") as? String).orEmpty().contains("background lookups"),
        )
    }

    @Test
    fun downloadSourceArrayAnswerReachesTheDownloadPath() {
        val pkg = writePackage(
            """
            myspoti.provide('download-source', function () {
              return [{ format: 'flac', url: 'https://example.com/a.flac', bitDepth: 24, sampleRate: 96000 }];
            });
            myspoti.provide('audio-source', function () { return []; });
            """,
        )
        val main = engine(pkg)
        val answer = main.callHook("download-source", emptyMap(), 5_000L)
        assertNotNull(answer)
        val files = answer!!["files"] as List<*>
        assertEquals("https://example.com/a.flac", (files.first() as Map<*, *>)["url"])
        assertNull("an empty array is no answer", main.callHook("audio-source", emptyMap(), 5_000L))
        assertEquals(OrpheonEngine.CALL_OK, main.lastCallFailure())
    }

    @Test
    fun hostListsTheResultsFeature() {
        val pkg = writePackage(
            """
            myspoti.provide('audio-source', function () {
              return { outcome: myspoti.features.indexOf('results') >= 0 ? 'not-found' : 'missing' };
            });
            """,
        )
        val answer = engine(pkg).callHook("audio-source", emptyMap(), 5_000L)
        assertEquals("not-found", answer?.get("outcome"))
    }

    @Test
    fun hostValuesReachTheScriptAsJavaScriptValues() {
        val pkg = writePackage(
            """
            myspoti.storage.set('text', 'abc');
            myspoti.storage.set('flag', true);
            myspoti.storage.set('count', 3);
            myspoti.provide('audio-source', function () {
              var hash = myspoti.util.sha256('x');
              return {
                hashType: typeof hash,
                hashStart: hash.slice(0, 4),
                textSame: myspoti.storage.get('text') === 'abc',
                flagSame: myspoti.storage.get('flag') === true,
                countType: typeof myspoti.storage.get('count'),
                localeType: typeof myspoti.locale,
                missing: myspoti.storage.get('none') === undefined
              };
            });
            """,
        )
        val answer = engine(pkg).callHook("audio-source", emptyMap(), 5_000L)
        assertEquals("string", answer?.get("hashType"))
        assertEquals("2d71", answer?.get("hashStart"))
        assertEquals(true, answer?.get("textSame"))
        assertEquals(true, answer?.get("flagSame"))
        assertEquals("number", answer?.get("countType"))
        assertEquals("string", answer?.get("localeType"))
        assertEquals(true, answer?.get("missing"))
    }

    @Test
    fun hookAnswerMapKeepsObjectsAndWrapsFileLists() {
        assertEquals(mapOf("url" to "u"), hookAnswerMap(mapOf("url" to "u")))
        assertEquals(mapOf("files" to listOf(mapOf("url" to "u"))), hookAnswerMap(listOf(mapOf("url" to "u"))))
        assertNull(hookAnswerMap(emptyList<Any>()))
        assertNull(hookAnswerMap("text"))
        assertNull(hookAnswerMap(null))
    }

    @Test
    fun instancesOfOneExtensionShareCompiledCodeButNotState() {
        val pkg = writePackage(
            """
            var calls = 0;
            myspoti.provide('audio-source', function (input) {
              calls++;
              return { url: 'https://example.com/a.flac', calls: calls };
            });
            """,
        )
        val main = engine(pkg)
        val lookup = engine(pkg, lookupOnly = true)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        assertTrue(lookup.ensureLoadedBlocking(5_000L))
        main.callHook("audio-source", mapOf("title" to "a"), 5_000L)
        val fromMain = main.callHook("audio-source", mapOf("title" to "b"), 5_000L)
        val fromLookup = lookup.callHook("audio-source", mapOf("title" to "c"), 5_000L)
        assertEquals("the main instance counts its own calls", 2L, (fromMain?.get("calls") as Number).toLong())
        assertEquals("the lookup instance has its own variables", 1L, (fromLookup?.get("calls") as Number).toLong())
    }

    @Test
    fun theLastRegularExpressionInputIsNotKeptBetweenCalls() {
        val pkg = writePackage(
            """
            myspoti.provide('audio-source', function (input) {
              if (input.title === 'match') /b+/.exec('aaabbbccc');
              return { url: 'https://example.com/a.flac', last: RegExp.lastMatch, input: RegExp.input };
            });
            """,
        )
        val main = engine(pkg)
        assertTrue(main.ensureLoadedBlocking(5_000L))
        val during = main.callHook("audio-source", mapOf("title" to "match"), 5_000L)
        assertEquals("bbb", during?.get("last"))
        val after = main.callHook("audio-source", mapOf("title" to "read"), 5_000L)
        assertEquals("the next call starts without the earlier match", "", after?.get("last"))
        assertEquals("the matched text is no longer held", "", after?.get("input"))
    }

    private fun engine(pkg: OrpheonPackage, lookupOnly: Boolean = false): OrpheonEngine =
        OrpheonEngine(app, pkg, OrpheonSettingsStore(app), lookupOnly = lookupOnly).also { engines += it }

    private fun writePackage(script: String): OrpheonPackage {
        val id = "test.lifecycle.p${counter.incrementAndGet()}"
        val directory = File(folder, id).apply { mkdirs() }
        File(directory, "main.js").writeText(script.trimIndent())
        val manifest = OrpheonManifest.parse(
            """
            {"id":"$id","name":"Lifecycle","version":"1.0.0","main":"main.js",
             "actions":[{"name":"audio.source"},{"name":"download.source"},{"name":"storage"},
                        {"name":"network","hosts":["example.com"]},{"name":"webview.auth"}]}
            """.trimIndent(),
        )!!
        File(app.filesDir, "orpheon-data/$id").deleteRecursively()
        return OrpheonPackage(manifest, directory)
    }

    private companion object {
        val counter = AtomicInteger()
    }

    @Test
    fun releasedSourceTextLeavesFunctionsRunning() {
        val context = org.mozilla.javascript.Context.enter()
        try {
            context.setOptimizationLevel(-1)
            context.languageVersion = org.mozilla.javascript.Context.VERSION_ES6
            val scope = context.initStandardObjects()
            val source = "function add(a, b) { /* source marker */ return a + b; }\n" +
                "var inner = function () { return function twice(x) { return 2 * x; }; }();"
            val script = context.compileString(source, "release-test.js", 1, null)
            OrpheonEngine.releaseSourceText(script)
            script.exec(context, scope)

            fun run(code: String): Any? = context.evaluateString(scope, code, "check.js", 1, null)
            assertEquals(5.0, org.mozilla.javascript.Context.toNumber(run("add(2, 3)")), 0.0)
            assertEquals(14.0, org.mozilla.javascript.Context.toNumber(run("inner(7)")), 0.0)
            val text = org.mozilla.javascript.Context.toString(run("add.toString() + inner.toString()"))
            assertFalse(text, text.contains("source marker"))
            assertFalse(text, text.contains("2 * x"))
        } finally {
            org.mozilla.javascript.Context.exit()
        }
    }
}
