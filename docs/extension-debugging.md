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

# One report file per extension, rewritten 1.5 s after each change
adb pull /sdcard/Android/data/com.music.spotishit/files/extension-debug/
```

Extension process exits are also written to the app log under the tag `SpotishitPlugins`.

## For extension authors

- Log through `ExtensionContext.log` (`d`, `i`, `w`, `e` with an optional `Throwable`).
  These lines and printed output appear in the console without any change to the extension.
- Return a `PluginError` with a specific code and a short message from `resolveStream` and
  `matchTrack`. The console shows both, and the dispatcher uses the code to decide whether to
  skip the extension for that track later (`NOT_FOUND` is remembered; network, timeout and
  rate-limit errors are not).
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
