# R8 and lookups by name

R8 shrinks the release build. It removes unused code, optimizes the rest, and shortens the names of library classes and of members. Classes that the app's source names (`com.music.**`, `com.metrolist.**`) keep their names.

Some code reaches a class by member name: `PlaybackReflect` and plain `getMethod`/`getField` calls. R8 sees no caller for a member that only these lookups use, so it would rename it, or inline it into its other callers and remove it. The lookup would then fail at run time, usually inside a `catch (Throwable ignored)`, and the feature would quietly stop working.

App classes call each other directly, except in the places listed below. Write new code that way too: the compiler then checks the call, and R8 can shorten and optimize the member. Java code that needs a suspend function uses `threads/BlockingCalls`, and a value that is private to a class gets an accessor there. Do not mark a function that Java calls as `internal`, because the compiler changes its name.

## Lookups that remain

| Where | What it reaches | Why by name |
| --- | --- | --- |
| The Direct classes in `stream/` (`Direct*`, `Drmare*`, `Protected*`, `StreamSession`, `StandbyDirect`, `PlaybackStart`, `NativePrefetch`, `DownloadReuse`, `DownloadRequest`, `PlaybackDownloadAuth`, `PlaybackBrowserDownloads`, `PlaybackAccounts`), the Direct parts of `CrossfadeStart`, `SpotishitPlugins.protectedClientToken`, `DownloadMetadata` (`runFfmpeg`) | `SongPlayer`, `SpotifyWebPlayer`, settings, the download list and each other | Not converted. `PlaybackReflect`, `LookupLog`, `NbStream.legacy` and `call`, `SoundFx.staticField` and `PlayerVolume.intercept` exist for them |
| `AppContext`, `Foreground` | `ActivityThread` | Hidden Android class |
| `HiddenUiRelease` | `WindowManagerGlobal` | Hidden Android class |
| `TvLanDiscovery` | `SystemProperties` | Hidden Android class |
| `QuickMotion`, `PlayingBars`, `RendererTrim` | `ValueAnimator.setDurationScale`, `AudioManager.getOutputLatency`, `Canvas.freeCaches` | Hidden Android methods |
| `SpicyNotification` | Fields of the Media3 session | Private in the library |
| `PlaybackArtwork` | The model of a Glide request | Private in the library |
| `OrpheonEngine` | Rhino's interpreter | Not public in the library |
| `DjVoicePack` | ONNX Runtime | Private members of the library |
| `MemoryProbe` | Names received as text | Developer tool |

## Generated keep rules

`LookupRulesPlugin` (`android/build-logic`) keeps the members that lookups need. Before each R8 build it reads the compiled app classes and follows every string constant that reaches a lookup: through parameters, fields, arrays, return values and joined strings, into `getMethod`, `getDeclaredMethod`, `getField`, `getDeclaredField` and comparisons with `Method.getName()`. It writes `android/app/build/generated/lookup-rules/<variant>.pro` with

- one rule for each class that is named in a string constant, with its constructors and Kotlin singletons, and
- one rule that keeps every looked-up member name on every class, including library classes.

A new lookup with a constant name therefore needs no hand-written rule. Calling the member directly is still better where that is possible.

The generator cannot see these uses of a name. They have a rule with a reason in `android/app/proguard-rules.pro`:

- names in the call stack (`SongPlayer.consumePlayOrigin`),
- names used outside the app's own code: native libraries, scripts in a WebView, Orpheon extension scripts, Rhino's own runtime, extensions and plugins.

A lookup whose name does not come from a constant is listed at the end of the generated file and in section F of the audit. `MemoryProbe#eval` is a developer tool that receives names as text; give it the names from the mapping file.

## Audit tool

`android/tools/r8/reflection_audit.py` checks the result independently. It reads the names from the source text and compares the compiled app classes before shrinking with the members in a release APK. The mapping file translates renamed classes back; members are compared by the name they have in the APK, so a renamed member is reported like a removed one.

```
cd android
./gradlew.bat :app:phoneTest --offline
python tools/r8/reflection_audit.py ../out-share/spotishit-phone-test-arm64.apk
```

It reports classes named in a string that are gone or renamed (A), explicit `("class", "member")` lookups that no longer resolve (B), names that no class declares any more (D), names gone from every app class (E), annotations whose elements repeat or are out of order (G), and calls to a method that its class does not have (H). These six lists should be empty. Section G is not about lookups: Android 17 refuses to load a dex file with such an annotation, and the app then crashes when it starts. R8 8.13.19 wrote one when it kept the class `kotlin.Deprecated`, which `proguard-rules.pro` therefore leaves out. Section H covers the calls that the build inserts into Compose and Glide (`LibraryHooksClassVisitor` in `build-logic`): they name app methods as text, the compiler does not see them, and a changed signature stops the app when it draws its first picture. `LibraryHookTargetsTest` checks the same three methods without an APK. Check each hit at its call site; a hit can be a name collision with an unrelated class or a word that is not a member. Record reviewed names in the script's `REVIEWED` table with the reason.

After exercising a change on a device, also search logcat for `NoSuchMethodException`, `NoSuchFieldException` and `ClassNotFoundException`.

## Resources found by name

The phone build shrinks resources in strict mode (`android/app/src/mobile/res/raw/keep.xml`): a resource stays only when code or another resource refers to its id. A name that is looked up at run time (`getIdentifier`), by another app (the launcher's icon pack files, Google Play services) or by nobody but still has to ship (licence texts) needs an entry in that file. The default mode also keeps every resource whose name occurs as a word somewhere in the code, which hides a missing entry but makes the APK about 0.1 MB larger. After adding a lookup, check the result:

```
aapt2 dump resources spotishit-phone-test-arm64.apk | grep <name>
```

## Reading a stack trace

A stack trace of a release build shows shortened names and, in place of a file and a line, the position in the method's code, such as `Unknown Source:42` (`SourceFile:42` for a few overloaded methods, which keep a table of lines). The mapping file of the same build restores class, method, file and line. Gradle stores it next to the APK:

- `out-share/spotishit-phone-test-arm64-mapping.txt.gz` (`:app:phoneTest`)
- `out-share/public/spotishit-<release>-phone-mapping.txt.gz` and `-tv-mapping.txt.gz` (`:app:publicRelease`)

Keep these files with every published release; they cannot be made again later. To read a trace, unpack the mapping and run Retrace, which is part of R8 (`com.android.tools:r8` in the Gradle cache):

```
gzip -dk spotishit-phone-test-arm64-mapping.txt.gz
java -cp r8-9.6.3.jar com.android.tools.r8.retrace.Retrace spotishit-phone-test-arm64-mapping.txt trace.txt
```

## 2026-12-08 audit

Phone test build `2563b73d…` had these broken lookups:

| Caller | Missing member | Effect |
| --- | --- | --- |
| `PlaybackOfflineLibrary.flow` | `Api.accountCacheKey`, `Api.libraryShortcuts` | With no usable connection, Home showed "Couldn't load Home" and Library "Couldn't load your library" instead of the saved snapshots; saved playlists, Liked Songs, albums and the account failed the same way |
| `SmartPicker` | `PlaybackService.getRepository` | Smart shuffle picks |
| `Controls` | `PlaybackService.handleSystemLike` | Like from gestures, headset and notification slots |
| `CrossfadeStart` | `CrossfadeFilterAudioProcessor.setFilterType` | Crossfade filter sweep |
| `PlaybackQueue`, `QueueActions`, `DjEngine` | `LocalShuffle.adopt` | Shuffle order after queue edits |
| `ProtectedSpotify` | `NativeHandoffGuard$Decision.getReassertLocalPlayback` | Direct handoff guard |
| `MusicFolder` | `FeedSnapshotCache.getLastSaveError` | Snapshot save error report |
| `PlaybackButtons` | `ImmutableIntArray.toArray` | Media notification button order and icons (logged "spotify layout unavailable") |
| `SeekStyle` | `SliderState.isDragging$material3_release` | Imported seek bar skins while dragging |
| `DjReflect` | `Response$Success.getData`, `Api.getFollowedArtists`, `Api.getSongs`, `SpotifySync.createPlaylistWithTrack`, `LibraryScreeenKt.openLibraryItem`, `SpicyLyrics.build` and others | AI DJ data reads |

Fixes: the offline snapshot loader is now direct Kotlin in `Api.offlineFlow`/`Api.offlineValue` (the reflective `PlaybackOfflineLibrary.flow` and `PlaybackOfflineValue` were removed), `PlaybackButtons.rebuild` calls `ImmutableIntArray.toArray` directly, and keep rules covered the remaining target classes (the generated rules do since 2026-12-22). After the fix the audit reports only `LikedSongsScreenKt.LikedSongsScreen$lambda$36$lambda$35` (called by the desktop shell, which was removed on 2026-12-14), which the Kotlin sources did not produce even before shrinking.

## 2026-12-16: Rhino runtime

The audit tool checks lookups in app code only, so it did not see this. Rhino, the JavaScript engine that runs Orpheon extensions, loads parts of its own runtime by class name: `VMBridge` picks `org.mozilla.javascript.jdk18.VMBridge_jdk18`, `Context` loads `regexp.RegExpImpl`, and `ScriptRuntime` creates the typed arrays, `ImporterTopLevel`, `JavaAdapter` and `NativeContinuation` through `LazilyLoadedCtor`. R8 had removed `VMBridge_jdk18`, so `Context.enter()` failed with `ExceptionInInitializerError: Failed to create VMBridge instance` and every Orpheon extension (Lossless FLAC, FLAC Bridge Multi) reported that it had no audio-source hook in release builds. `proguard-rules.pro` keeps exactly the parts that Rhino looks up by name and leaves everything else to R8. Rhino also reads the frames of `Interpreter.interpretLoop` for a script's stack trace, and leaves out frames whose file name ends in `.java` when it adds a position to an error message; the rules keep both working. When Rhino is updated, compare the results of a broad set of scripts between the original library and the one R8 produced. `OrpheonEngine.ensureLoaded` also catches a failed `enter()` and stores it as the extension's load error, so the extension reports "could not start: …" instead of a missing hook.
