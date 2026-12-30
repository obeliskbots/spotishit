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

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.metrolist.http.SystemOrder
import com.music.spotui.plugin.host.ServerFailures
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.threads.Workers
import java.io.Closeable
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.Script
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.WrapFactory
import org.mozilla.javascript.Wrapper
import org.mozilla.javascript.regexp.RegExpImpl
import kotlin.math.abs

/**
 * Runs one installed Orpheon extension.
 *
 * Orpheon extensions are a `manifest.json` and a JavaScript file that registers hooks through a
 * host object called `myspoti`. This class executes that script in Rhino 1.8.1, the engine the
 * Orpheon API documents, on a dedicated thread, and exposes the parts of the API that a playback
 * or download source needs: hooks, synchronous HTTP with the manifest's host allowlist, key-value
 * storage, settings, notifications and playback state.
 *
 * Every call into the script is serialised on one thread because a Rhino context belongs to the
 * thread that entered it. A hook that exceeds its budget is logged and abandoned; the caller then
 * moves to the next provider as it would for a provider that answered "nothing".
 *
 * A provider can run a further instance with [lookupOnly] set, with its own thread and script
 * context, so background lookups run next to a tapped song's lookup instead of in front of it.
 * All instances of one extension share its storage and its per-minute HTTP request limit;
 * lookup-only instances leave part of that limit unused so a tap can always reach the network.
 */
class OrpheonEngine(
    context: Context,
    val pkg: OrpheonPackage,
    private val settingsStore: OrpheonSettingsStore,
    val lookupOnly: Boolean = false,
    /** True for the copies of the script that run one lane of `myspoti.sources.race`. */
    private val raceLane: Boolean = false,
) : Closeable {

    /** State every instance of one extension shares: its storage and its recent HTTP requests. */
    private class SharedState {
        val storageLock = Any()
        var storage: JSONObject? = null
        val httpTimes = ArrayDeque<Long>()
    }

    private class PriorityTask<T>(
        private val priority: Int,
        private val seq: Long,
        callable: () -> T,
    ) : FutureTask<T>(callable), Comparable<PriorityTask<*>> {
        override fun compareTo(other: PriorityTask<*>): Int {
            val byPriority = priority.compareTo(other.priority)
            return if (byPriority != 0) byPriority else seq.compareTo(other.seq)
        }
    }

    private val appContext = context.applicationContext
    private val lastCallFailure = ThreadLocal<Int>()
    private val lastCallNetworkFailures = ThreadLocal<Int>()
    private val taskSeq = AtomicLong(0L)
    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        PriorityBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "orpheon-${pkg.manifest.id}").apply { isDaemon = true }
    }
    private val hooks = ConcurrentHashMap<String, Function>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<Function>>()
    private val shared: SharedState = sharedStates.getOrPut(pkg.manifest.id) { SharedState() }.also { state ->
        // A new primary instance (after an install, update or settings refresh) reads the stored
        // values from disk again.
        if (!lookupOnly) synchronized(state.storageLock) { state.storage = null }
    }
    private val httpTimes get() = shared.httpTimes
    private val storageFile = File(appContext.filesDir, "orpheon-data/${pkg.manifest.id}/storage.json")
    private val httpClient = sharedHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(LocalNetworkAccess.dns(appContext, SystemOrder))
        .build()
    private var rhinoContext: RhinoContext? = null
    private var rhinoScope: Scriptable? = null

    /** True while the script's top-level code runs for the first time on this instance. */
    @Volatile
    private var loadingScript = false

    /** True when the script asked for an `online` event while its top-level code ran. */
    @Volatile
    private var onlineRequestedDuringLoad = false

    /** True once a storage write from a lookup instance's start-up code was left out. */
    @Volatile
    private var loggedLoadWriteSkip = false

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var closed = false
    private val runningPrefetch = AtomicBoolean(false)
    private val cancelPrefetch = AtomicBoolean(false)
    private val activePrefetchCall = AtomicReference<okhttp3.Call?>(null)
    private val activePrefetchKey = AtomicReference<String?>(null)
    private val activeCallCancelled = AtomicReference<AtomicBoolean?>(null)
    private val activeCallHttp = AtomicReference<okhttp3.Call?>(null)

    /**
     * Counts the script's HTTP requests that ended without an answer (a timeout, a refused or
     * reset connection, an unknown host) during the hook call that is running. Only one hook call
     * runs at a time, so requests made through `http.all` on the pool threads count for it too.
     */
    private val activeCallNetworkFailures = AtomicReference<AtomicInteger?>(null)

    /**
     * Unchecked [Error] thrown inside host HTTP callbacks when a hook call times out or a
     * background prefetch is preempted. Because Mozilla Rhino JavaScript `try/catch` blocks do not
     * catch `java.lang.Error`, throwing this unwinds stalled extension code immediately instead of
     * letting a caught exception continue into additional fallback HTTP calls.
     */
    internal class HookAbortedError : Error("Orpheon hook cancelled")

    /** True when the script registered a hook named [name]. */
    fun hasHook(name: String): Boolean = hooks.containsKey(name)

    /** True when the script listens to [event]. */
    fun hasListener(event: String): Boolean = listeners[event]?.isNotEmpty() == true

    /** The reason the script could not be loaded, or null. */
    fun loadError(): String? = loadError

    /** True when the most recent background prefetch call was preempted by an interactive tap. */
    fun wasPrefetchCancelled(): Boolean = cancelPrefetch.get()

    /**
     * Stops the background lookup that is running now, if any, so more urgent background work can
     * use this instance. The stopped lookup reports [wasPrefetchCancelled].
     */
    fun preemptPrefetch() {
        if (!runningPrefetch.get()) return
        cancelPrefetch.set(true)
        activePrefetchCall.getAndSet(null)?.cancel()
    }

    /** True when a background prefetch for [key] is currently executing inside Rhino. */
    fun isPrefetchRunningKey(key: String): Boolean =
        runningPrefetch.get() && activePrefetchKey.get() == key

    private fun <T> submitPriority(priority: Int, task: () -> T): FutureTask<T> {
        val future = PriorityTask(priority, taskSeq.incrementAndGet(), task)
        executor.execute(future)
        return future
    }

    /**
     * Loads the script and waits at most [timeoutMs]. The first playback needs this because the
     * hook table only exists once the script has run; later calls return the cached result.
     */
    fun ensureLoadedBlocking(timeoutMs: Long = 3_000L): Boolean {
        if (closed) return false
        if (rhinoContext != null) return true
        if (loadError != null) return false
        val future = submitPriority(PRIORITY_INTERACTIVE) { ensureLoaded() != null }
        return runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    /**
     * Calls the hook [name] with [argument] and returns the answer converted to Kotlin values.
     * Returns null when the script has no such hook, has no answer, or fails.
     * Interactive calls use [PRIORITY_INTERACTIVE] so they jump ahead of queued background prefetch.
     */
    fun callHook(
        name: String,
        argument: Map<String, Any?>,
        timeoutMs: Long,
        priority: Int = PRIORITY_INTERACTIVE,
        trackKey: String? = null,
    ): Map<String, Any?>? = hookAnswerMap(callHookValue(name, argument, timeoutMs, priority, trackKey))

    /**
     * Calls the hook [name] with [argument] and returns the script's answer as Kotlin maps, lists
     * and primitives, without reading it as a source answer. Block hooks (`home`, `menu`, …)
     * answer lists, and the `message` hook may answer any value. Null when the script has no such
     * hook, has no answer, or fails.
     */
    fun callHookValue(
        name: String,
        argument: Any?,
        timeoutMs: Long,
        priority: Int = PRIORITY_INTERACTIVE,
        trackKey: String? = null,
    ): Any? {
        lastCallFailure.set(CALL_OK)
        lastCallNetworkFailures.set(0)
        if (closed) return null
        val networkFailures = AtomicInteger(0)
        val isPrefetch = priority >= PRIORITY_PREFETCH
        if (!isPrefetch) {
            // Preempt any in-flight background prefetch HTTP request immediately so the single
            // Rhino thread starts the user's interactive playback lookup without stalling.
            cancelPrefetch.set(true)
            activePrefetchCall.getAndSet(null)?.cancel()
        }
        val callCancelled = AtomicBoolean(false)
        val future = submitPriority(priority) {
            if (callCancelled.get()) return@submitPriority null
            activeCallCancelled.set(callCancelled)
            activeCallNetworkFailures.set(networkFailures)
            if (isPrefetch) {
                cancelPrefetch.set(false)
                activePrefetchKey.set(trackKey)
                runningPrefetch.set(true)
            }
            try {
                val context = ensureLoaded() ?: return@submitPriority null
                val scope = rhinoScope ?: return@submitPriority null
                val function = hooks[name] ?: return@submitPriority null
                val jsArgument = toJs(argument, context, scope)
                jsToKotlin(function.call(context, scope, scope, arrayOf(jsArgument)))
            } catch (_: HookAbortedError) {
                null
            } finally {
                forgetRegExpInput()
                activeCallCancelled.compareAndSet(callCancelled, null)
                activeCallNetworkFailures.compareAndSet(networkFailures, null)
                activeCallHttp.set(null)
                if (isPrefetch) {
                    runningPrefetch.set(false)
                    activePrefetchKey.set(null)
                    activePrefetchCall.set(null)
                }
            }
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            callCancelled.set(true)
            if (activeCallCancelled.get() === callCancelled) {
                activeCallHttp.getAndSet(null)?.cancel()
            }
            future.cancel(true)
            lastCallFailure.set(CALL_TIMED_OUT)
            Log.w(TAG, "${pkg.manifest.id}: $name did not answer in ${timeoutMs}ms")
            debug(ExtensionDebug.Level.WARN, "$name did not answer in ${timeoutMs}ms")
            null
        } catch (error: Exception) {
            callCancelled.set(true)
            future.cancel(true)
            if (error is InterruptedException) Thread.currentThread().interrupt()
            if (activeCallCancelled.get() === callCancelled) {
                activeCallHttp.getAndSet(null)?.cancel()
            }
            lastCallFailure.set(CALL_FAILED)
            if (!isPrefetch || !cancelPrefetch.get()) {
                Log.w(TAG, "${pkg.manifest.id}: $name failed: ${error.cause?.message ?: error.message}")
                debug(ExtensionDebug.Level.ERROR, "$name failed: ${error.cause?.message ?: error.message}")
            }
            null
        } finally {
            lastCallNetworkFailures.set(networkFailures.get())
        }
    }

    /**
     * How the most recent [callHook] made on the calling thread ended: [CALL_OK] when the script
     * answered (including an empty answer), [CALL_TIMED_OUT] when it did not answer in time, or
     * [CALL_FAILED] when the call threw. Providers use it to tell a missing song apart from a
     * script or network failure.
     */
    fun lastCallFailure(): Int = lastCallFailure.get() ?: CALL_OK

    /**
     * How many of the script's HTTP requests ended without an answer during the most recent
     * [callHook] made on the calling thread. When a script reports that it found nothing after one
     * of its servers did not answer, the empty answer may only mean that server was slow, so
     * providers do not take it as proof that the song is missing.
     */
    fun lastCallNetworkFailures(): Int = lastCallNetworkFailures.get() ?: 0

    /** Delivers an event to the script's listeners without waiting for the answer. */
    fun emit(event: String, argument: Map<String, Any?>) {
        if (closed) return
        // A lookup instance runs the same script for background lookups only. Events that start
        // sign-in, verification or settings work go to the main instance, which owns that state.
        if (lookupOnly) return
        val registered = listeners[event] ?: return
        if (registered.isEmpty()) return
        runCatching {
            submitPriority(PRIORITY_EVENT) {
                val context = ensureLoaded() ?: return@submitPriority
                val scope = rhinoScope ?: return@submitPriority
                val jsArgument = toJs(argument, context, scope)
                // Each event has the Orpheon time limit for its kind. When it runs out, the
                // listener is stopped at its next network request, sleep or storage call, so the
                // extension's hooks do not wait behind it for longer than that.
                val stop = AtomicBoolean(false)
                activeCallCancelled.set(stop)
                val budgetMs = eventBudgetMs(event)
                val watchdog = eventWatchdog.schedule({
                    stop.set(true)
                    if (activeCallCancelled.get() === stop) activeCallHttp.getAndSet(null)?.cancel()
                }, budgetMs, TimeUnit.MILLISECONDS)
                try {
                    for (listener in registered) {
                        if (stop.get()) break
                        runCatching { listener.call(context, scope, scope, arrayOf(jsArgument)) }
                            .onFailure { error ->
                                if (error is HookAbortedError || stop.get()) {
                                    Log.w(TAG, "${pkg.manifest.id}: $event listener stopped after ${budgetMs}ms")
                                    debug(ExtensionDebug.Level.WARN, "$event listener stopped after ${budgetMs}ms")
                                } else {
                                    Log.w(TAG, "${pkg.manifest.id}: $event listener failed: ${error.message}")
                                }
                            }
                    }
                } finally {
                    forgetRegExpInput()
                    watchdog.cancel(false)
                    activeCallCancelled.compareAndSet(stop, null)
                    activeCallHttp.set(null)
                }
            }
        }
    }

    /** The Orpheon time limit for one delivery of [event]. */
    private fun eventBudgetMs(event: String): Long = when (event) {
        "setting", "online" -> 30_000L
        "auth" -> 10_000L
        else -> 3_000L
    }

    /** Tells the script that a button setting was pressed. */
    fun fireSetting(key: String) {
        OrpheonAuthHost.noteListenerAction(pkg.manifest.id)
        emit("setting", mapOf("key" to key, "pressed" to true))
    }

    /** Tells the script that a toggle, choice, text or number setting changed. */
    fun fireSettingChanged(key: String) {
        emit("setting", mapOf("key" to key))
    }

    /** Reads the current song for `myspoti.player.current()`. */
    fun currentTrack(): Map<String, Any?>? {
        val song = currentSong() ?: return null
        val descriptor = com.music.spotui.stream.PluginRoutes.descriptor(
            song,
            com.music.spotui.stream.PluginRoutes.playbackTier(appContext),
            pinned = false,
        )
        return OrpheonTracks.map(descriptor, OrpheonTracks.quality(descriptor.preferredQuality))
    }

    private fun currentSong(): SongsModel? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return com.music.spotui.queue.QueueTools.selectedSong()
        }
        var result: SongsModel? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            result = runCatching { com.music.spotui.queue.QueueTools.selectedSong() }.getOrNull()
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return result
    }

    /** Loads the script on the engine thread. Returns the Rhino context, or null on failure. */
    private fun ensureLoaded(): RhinoContext? {
        rhinoContext?.let { return it }
        if (loadError != null) return null
        val context = try {
            RhinoContext.enter()
        } catch (error: Throwable) {
            // The JavaScript engine itself could not start, for example because a Rhino class it
            // loads by name is missing from the build. The error is kept so later calls report it
            // at once instead of starting the engine again.
            loadError = (error.cause ?: error).message ?: error.javaClass.simpleName
            Log.e(TAG, "${pkg.manifest.id}: the JavaScript engine could not start: $loadError", error)
            debug(ExtensionDebug.Level.ERROR, "The JavaScript engine could not start: $loadError")
            return null
        }
        return try {
            context.setOptimizationLevel(-1)
            context.languageVersion = RhinoContext.VERSION_ES6
            // Asks Rhino not to prepare source text for Function.prototype.toString. Rhino 1.8.1
            // still hands the file's text to the compiled code, so compiledScript releases that
            // text after compiling (releaseSourceText).
            context.setGeneratingSource(false)
            // Strings, numbers and booleans returned by host methods (storage, settings, util,
            // locale) reach the script as JavaScript values, as in the Orpheon API. Rhino would
            // otherwise wrap them as Java objects, so `typeof` reports "object", `=== true` and
            // `=== 'text'` are false, and string methods such as `slice` are missing.
            context.wrapFactory = WrapFactory().apply { isJavaPrimitiveWrap = false }
            val scope = context.initStandardObjects()
            val host = Host(context, scope)
            ScriptableObject.putProperty(scope, "myspoti", RhinoContext.javaToJS(host, scope))
            ScriptableObject.putProperty(scope, "console", consoleObject(context, scope))
            onlineRequestedDuringLoad = false
            loadingScript = true
            try {
                compiledScript(context).exec(context, scope)
            } finally {
                loadingScript = false
                forgetRegExpInput()
            }
            rhinoContext = context
            rhinoScope = scope
            Log.i(
                TAG,
                "loaded ${pkg.manifest.id} ${pkg.manifest.version} with hooks ${hooks.keys}" +
                    if (lookupOnly) " (lookup instance)" else "",
            )
            debug(ExtensionDebug.Level.INFO, "Loaded script ${pkg.manifest.version} with hooks ${hooks.keys}")
            // The main instance tells the script that the network is available once, unless the
            // script already asked for that event while it loaded. Lookup instances only answer
            // lookups and receive no events.
            if (!lookupOnly && !onlineRequestedDuringLoad &&
                listeners["online"]?.isNotEmpty() == true && isDeviceOnline()
            ) {
                emit("online", emptyMap())
            }
            context
        } catch (error: Throwable) {
            loadError = error.message ?: error.javaClass.simpleName
            Log.e(TAG, "${pkg.manifest.id}: could not load ${pkg.manifest.main}: $loadError", error)
            debug(ExtensionDebug.Level.ERROR, "Could not load ${pkg.manifest.main}: $loadError")
            runCatching { RhinoContext.exit() }
            null
        }
    }

    /**
     * The extension's script compiled once for all of its instances (the main one, the lookup
     * instance and the race lanes). Rhino's compiled code is read-only and each instance runs it
     * in its own scope and context, so the instances share one copy instead of holding one each.
     * The file's path, size and time identify the copy; an updated package compiles again.
     */
    private fun compiledScript(context: RhinoContext): Script {
        val file = File(pkg.directory, pkg.manifest.main)
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        compiledScripts[pkg.manifest.id]?.takeIf { it.key == key }?.let { return it.script }
        val script = context.compileString(file.readBytes().decodeToString(), pkg.manifest.main, 1, null)
        releaseSourceText(script)
        compiledScripts[pkg.manifest.id] = CompiledScript(key, script)
        return script
    }

    /**
     * Drops what the script's last regular expression matched. Rhino keeps the input of the last
     * match (`RegExp.input`, `lastMatch`, `leftContext`, `rightContext`) in its context until the
     * next match, and a script that matched against a large response would keep that whole text
     * alive between calls. Runs on the engine thread after each load, hook call and event.
     */
    private fun forgetRegExpInput() {
        val context = rhinoContext ?: RhinoContext.getCurrentContext() ?: return
        runCatching { ScriptRuntime.setRegExpProxy(context, RegExpImpl()) }
    }

    override fun close() {
        closed = true
        // The main instance is closed when its extension is removed, disabled or replaced, so the
        // compiled copy is no longer needed; a new instance of the same files compiles it again.
        if (!lookupOnly && !raceLane) compiledScripts.remove(pkg.manifest.id)
        synchronized(raceEngines) {
            raceEngines.forEachIndexed { index, engine ->
                runCatching { engine?.close() }
                raceEngines[index] = null
            }
        }
        runCatching {
            submitPriority(PRIORITY_INTERACTIVE) { runCatching { RhinoContext.exit() } }
        }
        executor.shutdownNow()
    }

    /** Adds a line from the script to the extension debug journal under its provider ID. */
    private fun debug(level: ExtensionDebug.Level, message: String) {
        ExtensionDebug.record("orpheon.${pkg.manifest.id}", ExtensionDebug.Kind.NOTE, level, message)
    }

    private fun consoleObject(context: RhinoContext, scope: Scriptable): Scriptable {
        val console = context.newObject(scope)
        for (name in listOf("log", "warn", "error")) {
            ScriptableObject.putProperty(console, name, object : BaseFunction(scope, scope) {
                override fun call(
                    cx: RhinoContext,
                    scope: Scriptable,
                    thisObj: Scriptable,
                    args: Array<out Any?>,
                ): Any? {
                    val message = args.joinToString(" ") { jsToKotlin(it)?.toString().orEmpty() }
                    Log.i(TAG, "${pkg.manifest.id}: $message")
                    debug(
                        when (name) {
                            "error" -> ExtensionDebug.Level.ERROR
                            "warn" -> ExtensionDebug.Level.WARN
                            else -> ExtensionDebug.Level.DEBUG
                        },
                        "console.$name: $message",
                    )
                    return Undefined.instance
                }
            })
        }
        return console
    }

    /** The `myspoti` object the script sees. */
    inner class Host(
        private val context: RhinoContext,
        private val scope: Scriptable,
    ) {
        val apiVersion: Int get() = 1

        val locale: String
            get() = runCatching { com.music.spotui.stream.Lang.tag() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()

        val features: Scriptable
            get() = context.newArray(scope, hostFeatures(appContext).toTypedArray<Any?>())

        val extension: Scriptable
            get() = context.newObject(scope).also { objectValue ->
                ScriptableObject.putProperty(objectValue, "id", pkg.manifest.id)
                ScriptableObject.putProperty(objectValue, "name", pkg.manifest.name)
                ScriptableObject.putProperty(objectValue, "version", pkg.manifest.version)
            }

        fun provide(name: String, function: Any?) {
            if (function !is Function) {
                throw RhinoContext.reportRuntimeError("provide(\"$name\") needs a function")
            }
            val action = pkg.manifest.actionForHook(name)
            if (action != null && !pkg.manifest.hasAction(action)) {
                throw RhinoContext.reportRuntimeError(
                    "provide(\"$name\") needs the $action action in the manifest",
                )
            }
            hooks[name] = function
        }

        fun on(event: String, function: Any?) {
            if (function !is Function) {
                throw RhinoContext.reportRuntimeError("on(\"$event\") needs a function")
            }
            val action = when (event) {
                "track", "playback", "queue" -> "playback.events"
                "setting" -> "settings.page"
                "online" -> "network"
                "auth" -> "webview.auth"
                else -> null
            }
            if (action != null && !pkg.manifest.hasAction(action)) {
                throw RhinoContext.reportRuntimeError("on(\"$event\") needs the $action action in the manifest")
            }
            listeners.getOrPut(event) { CopyOnWriteArrayList() }.add(function)
        }

        fun notify(message: Any?) {
            val text = jsToKotlin(message)?.toString().orEmpty().take(200)
            if (text.isBlank()) return
            if (!OrpheonNotices.shared.allow(pkg.manifest.id, text)) {
                debug(ExtensionDebug.Level.DEBUG, "notice not shown again yet: $text")
                return
            }
            // Extensions write notices in their own language; they are shown in the app's language,
            // and only while the listener has this extension's page open or just left it. Other
            // notices go to the extension's debug journal (ExtensionAttention).
            com.music.spotui.extensions.ExtensionAttention.offer("orpheon.${pkg.manifest.id}", text) {
                com.music.spotui.update.NoticeTranslator.show(appContext, text)
            }
        }

        fun log(message: Any?) {
            val text = jsToKotlin(message)?.toString().orEmpty().take(2000)
            Log.i(TAG, "${pkg.manifest.id}: $text")
            debug(ExtensionDebug.Level.DEBUG, "log: $text")
        }

        fun query(values: Any?): String {
            val map = (jsToKotlin(values) as? Map<*, *>) ?: return ""
            return map.entries.mapNotNull { entry ->
                val value = entry.value ?: return@mapNotNull null
                val key = URLEncoder.encode(entry.key.toString(), "UTF-8").replace("+", "%20")
                val encoded = URLEncoder.encode(value.toString(), "UTF-8").replace("+", "%20")
                "$key=$encoded"
            }.joinToString("&")
        }

        fun getHttp(): Http = Http()

        fun getStorage(): Storage = Storage()

        fun getSettings(): Settings = Settings()

        fun getPlayer(): Player = Player()

        fun getUtil(): Util = Util()

        fun getWork(): Work = Work()

        fun getUi(): Ui = Ui()

        /** `myspoti.spotify.<area>.<method>(...)`, built from [OrpheonSpotify.METHODS]. */
        fun getSpotify(): Scriptable = spotifyObject(context, scope)

        /** `myspoti.sources.race(hook, query, lanes)`. */
        fun getSources(): Sources = Sources()

        /** `myspoti.page.post(data)`: sends to the extension's page while it is open. */
        fun getPage(): Page = Page()

        /** Opens an isolated WebView sign-in/verification sheet when `webview.auth` is declared. */
        fun getAuth(): Auth = Auth()
    }

    /** `myspoti.http`, synchronous like the Orpheon API. */
    inner class Http {
        @JvmOverloads
        fun get(url: String, options: Any? = null): Scriptable =
            requestInternal("GET", url, null, options)

        @JvmOverloads
        fun post(url: String, body: Any? = null, options: Any? = null): Scriptable =
            requestInternal("POST", url, body, options)

        fun request(options: Any?): Scriptable {
            val map = optionMap(options)
            val url = map["url"] as? String
                ?: throw RhinoContext.reportRuntimeError("http.request needs a url")
            val method = (map["method"] as? String)?.uppercase() ?: "GET"
            return requestInternal(method, url, map["body"], map)
        }

        fun all(requests: Any?): Scriptable {
            val list = (jsToKotlin(requests) as? List<*>) ?: emptyList<Any?>()
            if (list.size > 4) {
                throw RhinoContext.reportRuntimeError("http.all: at most 4 requests at once")
            }
            val context = rhinoContext ?: RhinoContext.getCurrentContext()
            val scope = rhinoScope ?: return context.newArray(context.initStandardObjects(), arrayOf<Any?>())
            val specs = list.map { entry ->
                val map = (entry as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
                    ?: emptyMap()
                val url = map["url"] as? String ?: error("http.all needs a url")
                val method = (map["method"] as? String)?.uppercase() ?: "GET"
                Triple(method, url, map)
            }
            val batch = RequestBatch()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
            val futures = ArrayList<java.util.concurrent.Future<RawResponse>>()
            val answers = try {
                for ((method, url, options) in specs) {
                    futures.add(parallelHttpPool.submit(java.util.concurrent.Callable {
                        runCatching { performRequest(method, url, options["body"], options, batch) }
                            .getOrElse { RawResponse(0, emptyMap(), "", error = it.message ?: it.javaClass.simpleName) }
                    }))
                }
                futures.map { it.get((deadline - System.nanoTime()).coerceAtLeast(0L), TimeUnit.NANOSECONDS) }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } finally {
                batch.closed.set(true)
                batch.calls.forEach { it.cancel() }
                futures.forEach { if (!it.isDone) it.cancel(true) }
            }
            // Rhino accepts only an Object[] here; an array typed Scriptable[] is refused.
            return context.newArray(
                scope,
                answers.map<RawResponse, Any?> { raw ->
                    if (raw.error != null) {
                        context.newObject(scope).also { errObj ->
                            ScriptableObject.putProperty(errObj, "error", raw.error)
                        }
                    } else {
                        responseObject(raw.status, raw.headers, raw.body)
                    }
                }.toTypedArray(),
            )
        }
    }

    /** One HTTP answer before it is turned into a JavaScript object. */
    private data class RawResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
        val error: String? = null,
    )

    private fun requestInternal(method: String, url: String, body: Any?, options: Any?): Scriptable {
        val answer = performRequest(method, url, body, options)
        return responseObject(answer.status, answer.headers, answer.body)
    }

    private class RequestBatch {
        val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
        val closed = AtomicBoolean()
    }

    private fun performRequest(method: String, url: String, body: Any?, options: Any?, batch: RequestBatch? = null): RawResponse {
        val map = optionMap(options)
        val headers = optionMap(map["headers"]).entries.associate { it.key.lowercase() to it.value.toString() }
        val timeoutMs = ((map["timeout"] as? Number)?.toLong() ?: 15_000L).coerceIn(1_000L, 20_000L)
        checkRequest(url, method)
        takeRateLimitSlot()
        val requestBody = when {
            body == null -> if (method in setOf("POST", "PUT", "PATCH")) {
                ByteArray(0).toRequestBody(null)
            } else {
                null
            }
            body is String -> body.toRequestBody(
                (headers["content-type"] ?: "text/plain; charset=utf-8").toMediaType(),
            )
            else -> {
                val json = when (val converted = jsToKotlin(body)) {
                    is Map<*, *> -> JSONObject(converted as Map<*, *>).toString()
                    is List<*> -> JSONArray(converted as List<*>).toString()
                    else -> converted?.toString().orEmpty()
                }
                json.toRequestBody(
                    (headers["content-type"] ?: "application/json; charset=utf-8").toMediaType(),
                )
            }
        }
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Myspoti-Extension/1 (${pkg.manifest.id})")
        for ((name, value) in headers) {
            if (name in FORBIDDEN_HEADERS || name == "content-type") continue
            runCatching { builder.header(name, value) }
        }
        builder.method(method, requestBody)
        val client = httpClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val isPrefetchCall = runningPrefetch.get()
        val callCancelFlag = activeCallCancelled.get()
        if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
            throw HookAbortedError()
        }
        val call = client.newCall(builder.build())
        batch?.calls?.add(call)
        activeCallHttp.set(call)
        if (isPrefetchCall) {
            activePrefetchCall.set(call)
        }
        if (batch?.closed?.get() == true || callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
            call.cancel()
            batch?.calls?.remove(call)
            activeCallHttp.compareAndSet(call, null)
            activePrefetchCall.compareAndSet(call, null)
            throw HookAbortedError()
        }
        val startedAt = System.currentTimeMillis()
        return try {
            call.execute().use { response ->
                val stream = response.body?.byteStream()
                val output = java.io.ByteArrayOutputStream()
                if (stream != null) {
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
                            throw HookAbortedError()
                        }
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) error("http: the answer is larger than 5 MB")
                        output.write(buffer, 0, read)
                    }
                }
                val responseHeaders = responseHeaderMap(response.headers)
                Log.d(
                    TAG,
                    "${pkg.manifest.id}: http $method $url -> ${response.code} (${output.size()}B, " +
                        "${System.currentTimeMillis() - startedAt}ms)",
                )
                if (ServerFailures.isStatus(response.code)) activeCallNetworkFailures.get()?.incrementAndGet()
                RawResponse(response.code, responseHeaders, output.toString(Charsets.UTF_8.name()))
            }
        } catch (aborted: HookAbortedError) {
            throw aborted
        } catch (error: Throwable) {
            if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
                throw HookAbortedError()
            }
            if (error is java.io.IOException) activeCallNetworkFailures.get()?.incrementAndGet()
            Log.w(
                TAG,
                "${pkg.manifest.id}: http $method $url failed after ${System.currentTimeMillis() - startedAt}ms: " +
                    (error.message ?: error.javaClass.simpleName),
            )
            throw RhinoContext.reportRuntimeError("http: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            batch?.calls?.remove(call)
            activeCallHttp.compareAndSet(call, null)
            if (isPrefetchCall) {
                activePrefetchCall.compareAndSet(call, null)
            }
        }
    }

    private fun optionMap(value: Any?): Map<String, Any?> =
        (jsToKotlin(value) as? Map<*, *>)?.entries
            ?.associate { it.key.toString() to it.value }
            ?: emptyMap()

    private fun responseObject(status: Int, headers: Map<String, String>, body: String): Scriptable {
        val context = rhinoContext ?: RhinoContext.getCurrentContext()
        val scope = rhinoScope ?: context.initStandardObjects()
        val response = context.newObject(scope)
        ScriptableObject.putProperty(response, "status", status)
        ScriptableObject.putProperty(response, "ok", status in 200..299)
        ScriptableObject.putProperty(response, "body", body)
        ScriptableObject.putProperty(response, "headers", toJs(headers, context, scope))
        ScriptableObject.putProperty(response, "json", object : BaseFunction(scope, scope) {
            override fun call(
                cx: RhinoContext,
                scope: Scriptable,
                thisObj: Scriptable,
                args: Array<out Any?>,
            ): Any? = runCatching {
                val parsed = org.json.JSONTokener(body).nextValue()
                jsonToJs(parsed, cx, scope)
            }.getOrElse { Undefined.instance }
        })
        return response
    }

    private fun checkRequest(url: String, method: String) {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: run {
                Log.w(TAG, "${pkg.manifest.id}: http checkRequest invalid uri: $url")
                throw RhinoContext.reportRuntimeError("http: not a valid address")
            }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad scheme: $url")
            throw RhinoContext.reportRuntimeError("http: only https addresses are allowed")
        }
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank() || uri.userInfo != null) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad host: $url")
            throw RhinoContext.reportRuntimeError("http: not a valid address")
        }
        if (isLocalHost(host)) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest local host: $host")
            throw RhinoContext.reportRuntimeError("http: local addresses are not allowed")
        }
        if (!pkg.manifest.hostAllowed(host, exactOnly = scheme == "http")) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest host not allowed: $host (allowed=${pkg.manifest.networkHosts})")
            throw RhinoContext.reportRuntimeError("http: $host is not in this extension's network hosts")
        }
        if (LocalNetworkAccess.refuses(appContext, host)) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest local network is off: $host")
            throw RhinoContext.reportRuntimeError("http: ${LocalNetworkAccess.REFUSED}")
        }
        if (method !in ALLOWED_METHODS) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad method: $method")
            throw RhinoContext.reportRuntimeError("http: $method is not allowed")
        }
    }

    private fun takeRateLimitSlot() {
        val cancelFlag = activeCallCancelled.get()
        while (true) {
            val waitMs = synchronized(httpTimes) {
                val now = System.currentTimeMillis()
                while (httpTimes.isNotEmpty() && now - httpTimes.first() > 60_000L) httpTimes.removeFirst()
                if (!lookupOnly) {
                    if (httpTimes.size >= HTTP_PER_MINUTE) {
                        throw RhinoContext.reportRuntimeError("http: more than $HTTP_PER_MINUTE requests in a minute")
                    }
                    httpTimes.addLast(now)
                    return
                }
                if (httpTimes.size < LOOKUP_HTTP_PER_MINUTE) {
                    httpTimes.addLast(now)
                    return
                }
                (60_000L - (now - httpTimes.first())).coerceIn(50L, 500L)
            }
            // A background lookup waits for a free request slot instead of failing, so a busy
            // minute is not mistaken for a song the extension does not carry. The wait ends when
            // the hook call times out.
            if (cancelFlag?.get() == true || closed) throw HookAbortedError()
            Thread.sleep(waitMs)
        }
    }

    /** True when background lookups have request slots left in the current minute. */
    fun lookupBudgetAvailable(): Boolean = synchronized(httpTimes) {
        val now = System.currentTimeMillis()
        while (httpTimes.isNotEmpty() && now - httpTimes.first() > 60_000L) httpTimes.removeFirst()
        httpTimes.size < LOOKUP_HTTP_PER_MINUTE - LOOKUP_START_RESERVE
    }

    /** `myspoti.storage`, a JSON key-value store capped at 512 KB. */
    inner class Storage {
        fun get(key: String): Any? {
            synchronized(shared.storageLock) {
                val values = loadStorage()
                if (!values.has(key)) return Undefined.instance
                return jsonToJs(values.opt(key), rhinoContext, rhinoScope)
            }
        }

        fun set(key: String, value: Any?) {
            if (skipStartupWrite(key)) return
            val converted = jsToKotlin(value)
            synchronized(shared.storageLock) {
                val values = loadStorage()
                values.put(key, if (converted == null) JSONObject.NULL else JSONObject.wrap(converted))
                if (values.toString().toByteArray(Charsets.UTF_8).size > MAX_STORAGE_BYTES) {
                    values.remove(key)
                    throw RhinoContext.reportRuntimeError("storage full (512 KB)")
                }
                saveStorage(values)
            }
        }

        fun remove(key: String) {
            if (skipStartupWrite(key)) return
            synchronized(shared.storageLock) {
                val values = loadStorage()
                values.remove(key)
                saveStorage(values)
            }
        }
    }

    /**
     * True when a storage write comes from a lookup instance's top-level script code. That code
     * runs again each time a lookup instance starts, and many scripts reset start-up state there
     * (for example a pending verification). The main instance owns that state, so the write is
     * left out; reads still see the shared values. Writes made later during lookups are kept.
     */
    private fun skipStartupWrite(key: String): Boolean {
        if (!lookupOnly || !loadingScript) return false
        if (!loggedLoadWriteSkip) {
            loggedLoadWriteSkip = true
            Log.d(TAG, "${pkg.manifest.id}: lookup instance left out start-up storage writes (first: $key)")
        }
        return true
    }

    /** The object the script stored as [entry] of the stored object [key], or null when there is none. */
    fun storedEntry(key: String, entry: String): JSONObject? =
        synchronized(shared.storageLock) { loadStorage().optJSONObject(key)?.optJSONObject(entry) }

    /** Must be called while holding [SharedState.storageLock]. */
    private fun loadStorage(): JSONObject {
        shared.storage?.let { return it }
        val values = runCatching {
            if (storageFile.isFile) JSONObject(storageFile.readBytes().decodeToString()) else JSONObject()
        }.getOrElse { JSONObject() }
        shared.storage = values
        return values
    }

    private fun saveStorage(values: JSONObject) {
        storageFile.parentFile?.mkdirs()
        // Written aside and renamed, so a process that ends or a storage that runs full during
        // the write leaves the previous values.
        val temporary = File(storageFile.path + ".tmp")
        temporary.writeText(values.toString())
        if (!temporary.renameTo(storageFile)) {
            storageFile.delete()
            temporary.renameTo(storageFile)
        }
    }

    /** `myspoti.settings`, read-only; the user edits values on the extension's page. */
    inner class Settings {
        fun get(key: String): Any? {
            val setting = pkg.manifest.settings.firstOrNull { it.key == key } ?: return Undefined.instance
            return settingsStore.valueFor(pkg.manifest.id, setting)
        }
    }

    /** `myspoti.player`. */
    inner class Player {
        fun current(): Any? = currentTrack()?.let { toJs(it, rhinoContext, rhinoScope) }

        fun play(): Boolean = control("play", -1L)

        fun pause(): Boolean = control("pause", -1L)

        fun next(): Boolean = control("next", -1L)

        fun previous(): Boolean = control("previous", -1L)

        fun seek(positionMs: Any?): Boolean =
            control("seek", (jsToKotlin(positionMs) as? Number)?.toLong() ?: throw RhinoContext.reportRuntimeError("player.seek needs a position in ms"))

        private fun control(command: String, positionMs: Long): Boolean {
            if (!pkg.manifest.hasAction("playback.control")) {
                throw RhinoContext.reportRuntimeError("player.$command needs the playback.control action in the manifest")
            }
            if (lookupOnly) return false
            Log.i(TAG, "${pkg.manifest.id}: player.$command")
            return OrpheonPlayer.control(appContext, command, positionMs)
        }
    }

    /** `myspoti.util`. */
    inner class Util {
        fun sleep(milliseconds: Int) {
            Thread.sleep(milliseconds.coerceIn(0, 2_000).toLong())
        }

        fun base64Encode(text: Any?): String =
            java.util.Base64.getEncoder()
                .encodeToString(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))

        fun base64Decode(text: Any?): String = runCatching {
            String(java.util.Base64.getDecoder().decode(text?.toString().orEmpty().trim()), Charsets.UTF_8)
        }.getOrElse {
            throw RhinoContext.reportRuntimeError("base64Decode: not base64")
        }

        fun md5(text: Any?): String = digestHex("MD5", text)

        fun sha1(text: Any?): String = digestHex("SHA-1", text)

        fun sha256(text: Any?): String = digestHex("SHA-256", text)

        fun hmacSha256(key: Any?, text: Any?): String {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(key?.toString().orEmpty().toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private fun digestHex(algorithm: String, text: Any?): String {
            val digest = MessageDigest.getInstance(algorithm)
            return digest.digest(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    /** `myspoti.work`. */
    inner class Work {
        fun whenOnline() {
            if (!pkg.manifest.hasAction("network")) {
                throw RhinoContext.reportRuntimeError("work.whenOnline needs the network action in the manifest")
            }
            if (lookupOnly) return
            if (loadingScript) onlineRequestedDuringLoad = true
            if (isDeviceOnline()) {
                emit("online", emptyMap())
            } else {
                // Asked while offline: the event is delivered once when a network with internet
                // access becomes available, as the Orpheon API describes.
                OnlineWaiters.add(appContext, this@OrpheonEngine)
            }
        }
    }

    /**
     * Engines that asked for an `online` event while the phone had no network. One default
     * network callback is registered while any engine waits; each waiting engine gets one event.
     */
    private object OnlineWaiters {
        private val waiting = java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<OrpheonEngine, Boolean>(),
        )
        private var callback: ConnectivityManager.NetworkCallback? = null

        @Synchronized
        fun add(context: Context, engine: OrpheonEngine) {
            waiting.add(engine)
            if (callback != null) return
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
            val next = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) deliver(manager)
                }
            }
            if (runCatching { manager.registerDefaultNetworkCallback(next) }.isSuccess) callback = next
        }

        @Synchronized
        private fun deliver(manager: ConnectivityManager) {
            val engines = waiting.toList()
            waiting.clear()
            callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            callback = null
            engines.filterNot { it.closed }.forEach { it.emit("online", emptyMap()) }
        }
    }

    private fun isDeviceOnline(): Boolean {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** `myspoti.auth`: launches an isolated WebView for `webview.auth` sign-in/verification flows. */
    inner class Auth {
        fun open(options: Any?): String {
            if (!pkg.manifest.hasAction("webview.auth")) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open denied (no webview.auth action)")
                throw RhinoContext.reportRuntimeError("auth.open needs the webview.auth action in the manifest")
            }
            if (lookupOnly) {
                // Sign-in results are delivered to the main instance only, so a page opened here
                // could never complete.
                throw RhinoContext.reportRuntimeError("auth.open is not available during background lookups")
            }
            val map = optionMap(options)
            val url = (map["url"] as? String)?.trim().orEmpty()
            val callback = (map["callback"] as? String)?.trim().orEmpty()
            val startUri = runCatching { URI(url) }.getOrNull()
                ?: run {
                    Log.w(TAG, "${pkg.manifest.id}: auth.open invalid url: $url")
                    throw RhinoContext.reportRuntimeError("auth.open: invalid url")
                }
            if (startUri.scheme?.lowercase() != "https" || startUri.host.isNullOrBlank()) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open non-https url: $url")
                throw RhinoContext.reportRuntimeError("auth.open: url must be https")
            }
            val endUri = runCatching { URI(callback) }.getOrNull()
                ?: run {
                    Log.w(TAG, "${pkg.manifest.id}: auth.open invalid callback: $callback")
                    throw RhinoContext.reportRuntimeError("auth.open: invalid callback")
                }
            val scheme = endUri.scheme?.lowercase().orEmpty()
            if (scheme.isBlank() || scheme in setOf("http", "javascript", "data", "file", "content", "intent", "about")) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open bad callback scheme: $callback")
                throw RhinoContext.reportRuntimeError("auth.open: callback scheme not allowed")
            }
            val hidden = map["hidden"] == true
            if (OrpheonAuthHost.busy()) {
                throw RhinoContext.reportRuntimeError("auth.open: another sign-in page is open")
            }
            val requestId = java.util.UUID.randomUUID().toString()
            Log.i(TAG, "${pkg.manifest.id}: auth.open id=$requestId hidden=$hidden url=$url")
            val request = OrpheonAuthHost.Request(
                extensionId = pkg.manifest.id,
                extensionName = pkg.manifest.name,
                requestId = requestId,
                url = url,
                callback = callback,
                hidden = hidden,
                askFirst = hidden,
                account = !hidden,
            )
            Handler(Looper.getMainLooper()).post {
                if (closed) return@post
                if (!OrpheonAuthHost.open(appContext, request)) {
                    emit("auth", mapOf("id" to requestId, "error" to "closed"))
                }
            }
            return requestId
        }
    }


    /** `myspoti.page`: talks to the extension's own page ([OrpheonPages]). */
    inner class Page {
        fun post(data: Any?): Boolean {
            if (!pkg.manifest.hasAction("webview.page")) {
                throw RhinoContext.reportRuntimeError("page.post needs the webview.page action in the manifest")
            }
            if (lookupOnly) return false
            return OrpheonPages.post(pkg.manifest.id, jsToKotlin(data))
        }

        fun post(): Boolean = post(null)
    }

    /** `myspoti.ui.refresh(surface)`: asks Spotishit to ask the extension's blocks again. */
    inner class Ui {
        fun refresh(surface: Any?) {
            val name = jsToKotlin(surface)?.toString().orEmpty()
            if (name !in REFRESHABLE) {
                throw RhinoContext.reportRuntimeError("ui.refresh: one of ${REFRESHABLE.joinToString()}")
            }
            if (lookupOnly) return
            OrpheonSurfaces.refresh(name)
        }
    }

    /** `myspoti.sources`: independent lanes of the same script, raced for one answer. */
    inner class Sources {
        fun race(hook: Any?, query: Any?, lanes: Any?): Any? = sourceRace(
            jsToKotlin(hook)?.toString().orEmpty(),
            jsToKotlin(query),
            jsToKotlin(lanes),
        )
    }

    /** The copies of the script that run the lanes of [sourceRace], made on first use. */
    private val raceEngines = arrayOfNulls<OrpheonEngine>(MAX_RACE_LANES)
    private val raceExecutor by lazy {
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "orpheon-race-${pkg.manifest.id}").apply { isDaemon = true }
        }
    }
    private val spotifyCallTimes = ArrayDeque<Long>()

    /**
     * Runs [hook] in up to four independent copies of the script at once, each with
     * `query.source` set to its lane name, and returns the first answer that is not empty. The
     * copies share nothing with this instance's script scope, start no sign-in and receive no
     * events, and cannot race in turn. Waits at most [RACE_TIMEOUT_MS], and stops when the call
     * that asked is cancelled.
     */
    private fun sourceRace(hook: String, query: Any?, lanes: Any?): Any? {
        if (raceLane) throw RhinoContext.reportRuntimeError("sources.race: not inside a race lane")
        if (hook !in RACE_HOOKS) throw RhinoContext.reportRuntimeError("sources.race: hook must be one of ${RACE_HOOKS.joinToString()}")
        val action = pkg.manifest.actionForHook(hook)
        if (action != null && !pkg.manifest.hasAction(action)) {
            throw RhinoContext.reportRuntimeError("sources.race: $hook needs the $action action")
        }
        val names = (lanes as? List<*>)?.map { it?.toString().orEmpty() }?.distinct()
            ?: throw RhinoContext.reportRuntimeError("sources.race: lanes must be an array")
        if (names.isEmpty() || names.size > MAX_RACE_LANES || names.any { !LANE_NAME.matches(it) }) {
            throw RhinoContext.reportRuntimeError("sources.race: one to four named lanes")
        }
        val input = (query as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
            ?: throw RhinoContext.reportRuntimeError("sources.race: query must be an object")
        val cancelled = activeCallCancelled.get()
        val deadline = android.os.SystemClock.elapsedRealtime() + RACE_TIMEOUT_MS
        val completion = java.util.concurrent.ExecutorCompletionService<Any?>(raceExecutor)
        val futures = names.mapIndexed { index, lane ->
            val engine = synchronized(raceEngines) {
                raceEngines[index] ?: OrpheonEngine(appContext, pkg, settingsStore, lookupOnly = true, raceLane = true)
                    .also { raceEngines[index] = it }
            }
            completion.submit {
                val left = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                engine.callHookValue(hook, input + ("source" to lane), left, PRIORITY_INTERACTIVE)
            }
        }
        try {
            var pending = futures.size
            while (pending > 0) {
                if (cancelled?.get() == true || closed) throw HookAbortedError()
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0) break
                val done = completion.poll(left.coerceAtMost(RACE_POLL_MS), TimeUnit.MILLISECONDS) ?: continue
                pending--
                val answer = runCatching { done.get() }.getOrNull()
                if (raceAnswerUsable(answer)) {
                    Log.i(TAG, "${pkg.manifest.id}: sources.race answered by lane ${names[futures.indexOf(done)]}")
                    return toJs(answer, rhinoContext, rhinoScope)
                }
            }
            return null
        } finally {
            futures.forEach { it.cancel(true) }
        }
    }

    private fun raceAnswerUsable(answer: Any?): Boolean = when (answer) {
        null -> false
        is List<*> -> answer.isNotEmpty()
        is Map<*, *> -> answer.isNotEmpty() && !(answer.containsKey("outcome") && !answer.containsKey("url") && !answer.containsKey("manifest"))
        is String -> answer.isNotBlank()
        else -> true
    }

    /** `myspoti.spotify`: one object per area, one function per method of [OrpheonSpotify.METHODS]. */
    private fun spotifyObject(context: RhinoContext, scope: Scriptable): Scriptable {
        val root = context.newObject(scope)
        for (area in OrpheonSpotify.AREAS) {
            val areaObject = context.newObject(scope)
            for (method in OrpheonSpotify.METHODS.filter { it.area == area }) {
                ScriptableObject.putProperty(areaObject, method.name, object : BaseFunction(scope, scope) {
                    override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? =
                        spotifyCall(area, method.name, args.map { jsToKotlin(it) }, cx, scope)
                })
            }
            if (area == "player") {
                ScriptableObject.putProperty(areaObject, "media", object : BaseFunction(scope, scope) {
                    override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? = null
                })
            }
            ScriptableObject.putProperty(root, area, areaObject)
        }
        ScriptableObject.putProperty(root, "media", object : BaseFunction(scope, scope) {
            override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? = null
        })
        return root
    }

    private fun spotifyCall(area: String, method: String, args: List<Any?>, cx: RhinoContext, scope: Scriptable): Any? {
        val name = "spotify.$area.$method"
        val right = OrpheonSpotify.rightFor(area, method) ?: throw RhinoContext.reportRuntimeError("$name: no such method")
        if (!hasSpotifyRight(right)) {
            throw RhinoContext.reportRuntimeError("$name: $right is not in this extension's manifest (actions)")
        }
        synchronized(spotifyCallTimes) {
            val now = android.os.SystemClock.elapsedRealtime()
            while (spotifyCallTimes.isNotEmpty() && now - spotifyCallTimes.first() > 60_000L) spotifyCallTimes.removeFirst()
            if (spotifyCallTimes.size >= SPOTIFY_PER_MINUTE) {
                throw RhinoContext.reportRuntimeError("$name: more than $SPOTIFY_PER_MINUTE spotify calls in a minute")
            }
            spotifyCallTimes.addLast(now)
        }
        val result = try {
            OrpheonSpotify.call(appContext, area, method, args)
        } catch (error: HookAbortedError) {
            throw error
        } catch (error: Throwable) {
            val message = (error.cause ?: error).message ?: error.javaClass.simpleName
            debug(ExtensionDebug.Level.WARN, "$name failed: $message")
            throw RhinoContext.reportRuntimeError("$name: $message")
        }
        return toJs(result, cx, scope)
    }

    /** Whether the manifest grants [right], also under its older `streaming service.` spelling. */
    private fun hasSpotifyRight(right: String): Boolean {
        if (pkg.manifest.hasAction(right)) return true
        // The Orpheon documentation spells the Spotify actions both ways.
        if (right.startsWith("spotify.") && pkg.manifest.hasAction("streaming service." + right.removePrefix("spotify."))) return true
        // Reading what plays is part of playback.events and library.read alike.
        if (right == "playback.events" && pkg.manifest.hasAction("library.read")) return true
        return false
    }

    companion object {
        private const val MAX_RACE_LANES = 4
        private const val RACE_TIMEOUT_MS = 13_000L
        private const val RACE_POLL_MS = 100L
        private const val SPOTIFY_PER_MINUTE = 60
        private val LANE_NAME = Regex("[a-zA-Z0-9_-]{1,40}")
        private val RACE_HOOKS = setOf("audio-source", "download-source", "lyrics")
        private val REFRESHABLE = setOf("home", "search", "menu", "player", "trackinfo")

        /**
         * The `myspoti.features` list: what this host supports beyond the base API. `sources.race`
         * is offered only on phones that are not low-end, because each lane is a further copy of
         * the script in memory.
         */
        fun hostFeatures(context: Context): List<String> = buildList {
            addAll(listOf("audio.expires", "audio.quality", "audio.source", "audio.ahead", "http.all", "status", "results"))
            if (!com.music.spotui.cache.BackgroundBudget.lowEndDevice(context)) add("sources.race")
            addAll(listOf("settings.section", "util.sleep", "lyrics.romanize"))
        }

        const val PRIORITY_INTERACTIVE = 0
        const val PRIORITY_EVENT = 1
        const val PRIORITY_PREFETCH = 2
        const val CALL_OK = 0
        const val CALL_TIMED_OUT = 1
        const val CALL_FAILED = 2
        private const val TAG = "Orpheon"
        private const val MAX_RESPONSE_BYTES = 5 * 1024 * 1024
        private const val MAX_STORAGE_BYTES = 512 * 1024
        /** HTTP requests one extension may send per minute across all of its instances. */
        private const val HTTP_PER_MINUTE = 120
        /** Share of [HTTP_PER_MINUTE] background lookups may use; the rest stays free for taps. */
        private const val LOOKUP_HTTP_PER_MINUTE = 96
        /** Free request slots a background lookup needs before it starts. */
        private const val LOOKUP_START_RESERVE = 8
        private val sharedStates = java.util.concurrent.ConcurrentHashMap<String, SharedState>()

        /** A compiled script and the identity of the file it was compiled from. */
        private class CompiledScript(val key: String, val script: Script)

        /** The compiled script of each extension, see [compiledScript]. */
        private val compiledScripts = java.util.concurrent.ConcurrentHashMap<String, CompiledScript>()

        /**
         * Rhino's `idata` field of an interpreted script and the `rawSource` and
         * `itsNestedFunctions` fields of its compiled data, or null when they cannot be reached.
         */
        private val sourceFields: Triple<java.lang.reflect.Field, java.lang.reflect.Field, java.lang.reflect.Field>? by lazy {
            runCatching {
                val data = Class.forName("org.mozilla.javascript.InterpreterData")
                val fields = Triple(
                    Class.forName("org.mozilla.javascript.InterpretedFunction").getDeclaredField("idata"),
                    data.getDeclaredField("rawSource"),
                    data.getDeclaredField("itsNestedFunctions"),
                )
                fields.toList().forEach { it.isAccessible = true }
                fields
            }.onFailure { Log.w(TAG, "script source text is kept: ${it.javaClass.simpleName}") }.getOrNull()
        }

        private val sourceReleaseFailed = AtomicBoolean(false)

        /**
         * Releases the source text Rhino keeps with a compiled script. Rhino stores the whole text
         * of the file in the compiled data of the script and of every function in it, and reads it
         * only for `Function.prototype.toString`; for a large extension that text takes megabytes
         * of memory for as long as the extension is loaded. After this, `toString` of an extension
         * function returns Rhino's short placeholder instead of the function's text, and the code
         * runs as before. When Rhino's fields cannot be reached, the text is kept.
         */
        internal fun releaseSourceText(script: Script) {
            val (idata, rawSource, nested) = sourceFields ?: return
            if (!idata.declaringClass.isInstance(script)) return
            runCatching {
                val pending = ArrayDeque<Any>()
                idata.get(script)?.let(pending::addLast)
                while (pending.isNotEmpty()) {
                    val data = pending.removeLast()
                    rawSource.set(data, null)
                    (nested.get(data) as? Array<*>)?.forEach { child -> child?.let(pending::addLast) }
                }
            }.onFailure {
                if (sourceReleaseFailed.compareAndSet(false, true)) {
                    Log.w(TAG, "script source text could not be released: ${it.javaClass.simpleName}")
                }
            }
        }
        private val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "transfer-encoding")
        private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")

        /** Ends events that run past their time limit; one daemon thread for every extension. */
        private val eventWatchdog: java.util.concurrent.ScheduledExecutorService by lazy {
            Workers.timer("orpheon-event-watchdog")
        }

        /** Shared base OkHttp client so Orpheon HTTP calls, probes and downloads reuse one pool. */
        internal val sharedHttpClient: OkHttpClient by lazy { com.music.spotui.net.SharedHttp.base }

        /** Bounded daemon pool reused across `http.all` batches so threads are not created per call. */
        private val parallelHttpPool: ThreadPoolExecutor by lazy {
            ThreadPoolExecutor(
                4,
                4,
                15L,
                TimeUnit.SECONDS,
                java.util.concurrent.LinkedBlockingQueue(),
            ) { runnable ->
                Thread(runnable, "orpheon-http-batch").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }
        }
    }
}

/** Converts a Kotlin value into a JavaScript value for the extension's scope. */
/**
 * Response headers as Orpheon extensions read them: lower-case names, with repeated values of one
 * name joined by ", ".
 */
internal fun responseHeaderMap(headers: okhttp3.Headers): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (index in 0 until headers.size) {
        val name = headers.name(index).lowercase(java.util.Locale.ROOT)
        val value = headers.value(index)
        map[name] = map[name]?.let { "$it, $value" } ?: value
    }
    return map
}

internal fun toJs(value: Any?, context: RhinoContext?, scope: Scriptable?): Any? {
    if (context == null || scope == null) return value
    return when (value) {
        null -> null
        is Map<*, *> -> context.newObject(scope).also { objectValue ->
            value.forEach { (key, item) ->
                ScriptableObject.putProperty(objectValue, key.toString(), toJs(item, context, scope))
            }
        }
        is List<*> -> context.newArray(scope, value.map { toJs(it, context, scope) }.toTypedArray())
        is Boolean, is String, is Number -> value
        else -> RhinoContext.javaToJS(value, scope)
    }
}

/** Converts a JavaScript value into Kotlin maps, lists and primitives. */
internal fun jsToKotlin(value: Any?): Any? = when (value) {
    null, Undefined.instance, Scriptable.NOT_FOUND -> null
    is Wrapper -> jsToKotlin(value.unwrap())
    is CharSequence -> value.toString()
    is NativeArray -> (0 until value.length).map { jsToKotlin(value.get(it)) }
    is Scriptable -> {
        val ids = runCatching { value.ids }.getOrNull().orEmpty()
        val map = LinkedHashMap<String, Any?>()
        for (id in ids) {
            val key = id.toString()
            map[key] = jsToKotlin(ScriptableObject.getProperty(value, key))
        }
        map
    }
    is Double -> if (value.isFinite() && value % 1.0 == 0.0 && abs(value) < 9.0e15) value.toLong() else value
    is Float -> value.toDouble()
    else -> value
}

/**
 * Turns a hook's answer into the map the providers read. Myspoti scripts answer
 * `download-source` with an array of files; that array is returned under `files`, which is the
 * key the download path reads. Other answers that are not objects count as no answer.
 */
internal fun hookAnswerMap(answer: Any?): Map<String, Any?>? = when (answer) {
    is Map<*, *> -> answer.entries.associate { it.key.toString() to it.value }
    is List<*> -> if (answer.isEmpty()) null else mapOf("files" to answer)
    else -> null
}

/** Converts parsed JSON into JavaScript values. */
internal fun jsonToJs(value: Any?, context: RhinoContext?, scope: Scriptable?): Any? {
    if (context == null || scope == null) return value
    return when (value) {
        is JSONObject -> context.newObject(scope).also { objectValue ->
            value.keys().forEach { key ->
                ScriptableObject.putProperty(objectValue, key, jsonToJs(value.opt(key), context, scope))
            }
        }
        is JSONArray -> context.newArray(
            scope,
            (0 until value.length()).map { jsonToJs(value.opt(it), context, scope) }.toTypedArray(),
        )
        JSONObject.NULL -> null
        else -> value
    }
}

/** True for names that must never be resolved by an extension's HTTP call. */
internal fun isLocalHost(host: String): Boolean {
    val name = host.lowercase()
    if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local")) return true
    if (name.contains(':')) return true
    val parts = name.split('.')
    if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
        val first = parts[0].toInt()
        val second = parts[1].toInt()
        return first == 0 || first == 10 || first == 127 ||
            (first == 169 && second == 254) ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168)
    }
    return false
}
