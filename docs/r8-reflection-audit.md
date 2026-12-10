# R8 and lookups by member name

Much of the app reaches its own classes, and some library classes, by member name: `PlaybackReflect`, `DeskKit`, `DjReflect`, `Refl` and plain `getMethod`/`getField` calls. The Gradle release build shrinks with R8 (`-dontobfuscate`, so names are kept but code is still optimized). R8 sees no direct caller for a member that only these lookups use, so it inlines it into its other callers and removes it. The lookup then fails at run time, usually inside a `catch (Throwable ignored)`, and the feature quietly stops working.

## Audit tool

`android/tools/r8/reflection_audit.py` compares the member names of the compiled app classes before shrinking with the members present in a release APK:

```
cd android
./gradlew.bat :app:phoneTest -x :app:lintVitalMobileRelease --configuration-cache --offline
python tools/r8/reflection_audit.py ../out-share/spotishit-phone-test-arm64.apk
```

It reports explicit `("class", "member")` lookups that no longer resolve (B), names that no class declares any more (D), and names gone from every app class (E). Check each hit at its call site; a hit can be a name collision with an unrelated class. Record reviewed collisions in the script's `REVIEWED` table with the reason. Fix real hits by calling the member directly (preferred) or with a `-keep` rule in `android/app/proguard-rules.pro`.

The tool does not see library members that are called on objects obtained at run time (for example `slots.getClass().getMethod("toArray")`). After exercising a change on a device, search logcat for `NoSuchMethodException` and `NoSuchFieldException`.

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
| `PlaybackArtists` | `SearchOverlay.songFor`, `SearchOverlay.dismissSheet` | Artist sheet from Search |
| `MusicFolder` | `FeedSnapshotCache.getLastSaveError` | Snapshot save error report |
| `PlaybackButtons` | `ImmutableIntArray.toArray` | Media notification button order and icons (logged "spotify layout unavailable") |
| `SeekStyle` | `SliderState.isDragging$material3_release` | Imported seek bar skins while dragging |
| Desk shell, `DjReflect` | `Response$Success.getData`, `Api.getFollowedArtists`, `Api.getSongs`, `SpotifySync.createPlaylistWithTrack`, `LibraryScreeenKt.openLibraryItem`, `SpicyLyrics.build` and others | Desktop shell panels and AI DJ data reads |

Fixes: the offline snapshot loader is now direct Kotlin in `Api.offlineFlow`/`Api.offlineValue` (the reflective `PlaybackOfflineLibrary.flow` and `PlaybackOfflineValue` were removed), `PlaybackButtons.rebuild` calls `ImmutableIntArray.toArray` directly, and `proguard-rules.pro` keeps the remaining target classes. After the fix the audit reports only `LikedSongsScreenKt.LikedSongsScreen$lambda$36$lambda$35` (called by `DeskPlaylistTools`), which the current Kotlin sources do not produce even before shrinking; that desktop shell hook was already stale.
