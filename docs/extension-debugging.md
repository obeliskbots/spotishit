# Debugging extensions

Spotishit keeps a debug journal for every extension: sandboxed `.sxt` bundles, extensions
installed as separate apps, and built-in providers such as Orpheon scripts. Use it to find out
why an extension was not asked, what it answered, how long it took, and what it fetched.

## On the phone

Settings > Extensions > (an extension) > Debug > **Debug console**. The extension's page also
shows its call count and last problem in the Debug card.

The console shows:

- **Summary**: connection state, calls (failed, timed out, average time), playback results
  (played, could not play, skipped), network requests, crashes, and the last problem.
- **Playback**: one line per track decision. "Played" names the source that played the
  track. "Could not play" gives the reason the extension or the host reported. "Skipped" means
  the dispatcher did not ask the extension and gives the reason. Typical reasons are a recent
  confirmed miss for the track, a recent process death, or an uncached lookup handed to
  background prefetch.
- **Calls**: every host call (`resolveStream`, `matchTrack`, `prefetchHints`, settings, downloads,
  lyrics) with its duration and result, including the plugin error code (`NOT_FOUND`,
  `AUTH_REQUIRED`, `RATE_LIMITED`, ...) and the stream transport, type and length.
- **Network**: every request a sandboxed extension made through the host, with method, address,
  status, redirect target, announced length and time. Query values are replaced by `…`, query
  names that look like tokens are hidden, and headers and bodies are never recorded.
- **Extension log**: the lines the extension wrote with `context.log` (`ExtensionLogger`) and
  anything it printed to standard output or standard error. Sandboxed extensions run in isolated
  processes, so these lines are not in the app's own log; the slot keeps them in
  `spotishit-diag/log.txt` in the extension's storage (256 KiB, then started again).
- **Process**: slot loads, load failures, lost connections, the system's exit record for the
  isolated process (crash, native crash, low memory, ...) and uncaught exception traces.

Actions:

- **Test with current song** asks only this extension for the song that is loaded in the
  player, as a pinned background request. Nothing is played, built-in sources cannot take over
  playback, and returned file descriptors are closed. The result is shown and added to the
  journal.
- **Share report** / **Copy report**: a plain-text report with the summary, the host journal
  and the extension log. Long-press any line to copy it.
- **Restart extension** stops the extension's process; the next request starts it again.
- **Clear** empties the journal and the extension log.

The journal holds the newest 400 events per extension and lasts until the app process ends.

## Over adb (no debuggable build needed)

```sh
# Live journal for all extensions
adb logcat -s SpotishitExt

# A sandboxed extension's own log lines, as written in its isolated process
adb logcat -s Ext.<last part of the extension id>

# One report file per extension, rewritten 1.5 s after a warning, error, crash or
# process event, and at most once a minute for routine calls and requests
adb pull /sdcard/Android/data/com.music.spotishit/files/extension-debug/
```

Extension process exits are also written to the app log under the tag `SpotishitPlugins`.

## For extension authors

- Log through `ExtensionContext.log` (`d`, `i`, `w`, `e` with an optional `Throwable`).
  These lines and printed output appear in the console without any change to the extension.
- Return a `PluginError` with a specific code and a short message from `resolveStream` and
  `matchTrack`. The console shows both, and the dispatcher uses the code to decide whether to
  skip the extension for that track later (`NOT_FOUND` is remembered; network, timeout and
  rate-limit errors are not). A `RATE_LIMITED` error pauses the extension for every track: for
  `retryAfterMs` when given, otherwise for 30 s, doubling each time the extension reports a rate
  limit again soon after its pause ended, up to 30 minutes. Playback shows such a failure as
  "is receiving too many requests right now", not as a missing track.
- Background requests (prefetch, cache warming) reach one extension at most once every 2.5 s,
  and once every 10 s for an hour after it reported a rate limit. Taps and the standby for the
  song that plays next are asked at once and move the next background request back. A sandboxed
  extension that also looks tracks up on its own (for example from `prefetchHints`) should pace
  those lookups as well; the bundled ARCOD extension waits 3 s between them and stops them for
  60 s after a refusal, doubling up to 15 minutes.
- A tap on a song that is pinned to one extension waits for that extension when it answers
  `RATE_LIMITED`: the host asks again after `retryAfterMs`, or after 1.5, 2.5 and 4 s, for up to
  12 s in all, instead of skipping the song. A rate-limit failure never moves the queue on to the
  next song.
- With "Follow my order exactly", a tap also asks an extension that is still waiting out a rate
  limit, in its place in the order. The wait may have been started by background work, and an
  extension that still refuses answers at once, so the next one is asked right after. Turning the
  switch on at Lossless shows a short "not recommended" notice.
- Without that switch, a tap at a lossless quality asks the lossless extensions together: the
  first in the order starts, the next joins 1 s later (or at once when one fails), and the first
  answer plays. Lossless extensions that run inside the app (Orpheon) and in their own process
  take part alike. Background work at a lossless quality goes to whichever lossless extension
  may be asked soonest, so it is shared among them instead of all going to the first.
- When an extension's stream server answers with an error status (HTTP 4xx or 5xx) during
  playback, the player retries once after 0.5 s and then moves to the next source; before, it
  retried for about 20 s and looked the song up again on each attempt. A song pinned to that
  extension then reports "could not play this track", not a missing track.
- An extension that reports three network failures in a row (for example its server answering
  HTTP 500 to every search) without serving a song is left alone by background work for 30 s,
  doubling with each further run of failures up to 10 min (`SourceMemory.SERVER_FAILURE_STREAK`,
  `backgroundHoldRemainingMs`). The predictive cache then caches from the next source. Taps still
  ask the extension, and a served song ends the hold.
- An order may hold any number of sources.
- Messages an extension shows itself (an Orpheon script's `notify`, a hosted extension's toast
  request) appear only while the listener has that extension's page or debug console open, or
  within 30 s of leaving it. At other times they are written to the extension's journal as a note
  ("notice kept here instead of shown"), so background status messages do not interrupt
  playback. Report a failure for a song through the returned `PluginError` instead.
- When starts are slow but the connection shows no trouble, the app's notice reads "Slow
  extension" rather than "Shitty connection", and caching and the parallel ask stay on.
- Do not log tokens, cookies or full signed addresses. The host hides query values in its own
  network lines, but it cannot change what an extension writes to its log.

## Code

- Journal: `modules/plugin-host/.../plugin/host/debug/ExtensionDebug.kt`
- Isolated slot logger and output capture: `bundle/RecordingExtensionLogger.kt`,
  `bundle/ExtensionSlotService.kt`
- Recording points: `binding/PluginBindingManager.execute` (calls, process loss),
  `dispatch/PluginDispatcher.resolvePlayback` (playback decisions),
  `bundle/ExtensionNetBroker.request` (network), `bundle/ExtensionSlotManager.bindBundle`
  (slot loads), `android/.../diag/ExtensionExitLog.kt` (exit records, crash traces),
  `android/.../orpheon/OrpheonEngine.kt` (Orpheon script `console` and `myspoti.log`)
- Screen: `android/.../ui/extensions/ExtensionDebugScreen.kt`
