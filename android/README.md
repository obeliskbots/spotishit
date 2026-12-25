# Spotishit Android Gradle Project

## Prerequisites

- JDK 21 (`JAVA_HOME`)
- Android SDK with `platforms;android-36` and `build-tools;36.0.0` (`ANDROID_HOME` or `local.properties`)

## Common Commands

Run these commands from the `android/` directory. The configuration cache is enabled in
`gradle.properties`; add `--offline` once dependencies are cached locally. Keep the Gradle daemon
running between commands: the first build in a new daemon is noticeably slower.

```bash
# Mobile app and Spotify unit tests
./gradlew testLocal

# Full local test suite including modules/plugin-host
./gradlew testLocalFull

# Only the unit tests related to the sources changed since the last passing run: changed test
# classes and tests that name a class or function declared in a changed file. A quick check while
# editing; run testLocal or testLocalFull before a build that is shared. Without an earlier
# passing run it runs every test.
./gradlew testChanged

# Android TV flavor unit tests (app/src/test; tests of the phone app alone are in app/src/testMobile)
./gradlew :app:testTvDebugUnitTest

# Targeted test class (--rerun runs it again when nothing has changed)
./gradlew :app:testMobileDebugUnitTest --tests '*PlaybackCacheLogicTest' --rerun

# Measurements that are skipped by default, such as FeedSnapshotCacheTest.measuresLargeLibraries
SPOTISHIT_BENCHMARKS=1 ./gradlew :app:testMobileDebugUnitTest --tests '*FeedSnapshotCacheTest' --rerun

# Thousands of simulated listening hours for "Count plays on Spotify" (CountSimulatorTest has the options)
SPOTISHIT_BENCHMARKS=1 ./gradlew :app:testMobileDebugUnitTest --tests '*CountSimulatorTest' --rerun

# Quick ARM64 phone APK (release code without R8) for trying a change on a device;
# written to ../out-share/spotishit-phone-arm64.apk and signed with the debug key unless the
# maintainers' update key is present. It is dexed incrementally and packages no baseline profile.
./gradlew :app:phone

# Release builds (R8 shrinking and resource shrinking enabled)
./gradlew :app:assembleMobileRelease :app:assembleTvRelease

# Lint, which release builds do not run
./gradlew :app:lintMobileRelease
```

## Optional Features

- Spicy Lyrics catalog access: the build ships a publishable client key in `app/src/main/assets/spicy/provider.json`, so the catalog works out of the box. `SPOTISHIT_SPICY_LYRICS_CLIENT_KEY` replaces it at build time, and listeners can paste their own key in the lyrics settings. Public lyrics sources remain available without a key.
- Last.fm (scrobbling and the Replay genre chart): needs an application key and shared secret from https://www.last.fm/api/account/create. Put them in `android/local.properties` (not committed) as `lastfm.apiKey=` and `lastfm.secret=`, or pass `-Pspotishit.lastfmApiKey=` and `-Pspotishit.lastfmSecret=` (for example from `~/.gradle/gradle.properties`). Both default to empty; the app then hides Last.fm sign-in and the genre chart. ListenBrainz needs no build setting: listeners paste their own user token in Settings > Account > Scrobbling.
- On-device DJ voice (`spotishit.bundleDjVoice`): disabled by default (`gradle.properties`) and always excluded from the `tv` flavor. Without it, the `mobile` flavor ships only the ONNX Runtime Java classes; users can download the Supertonic 3 voice pack (the converted model files) and the ONNX Runtime pack (native libraries for the device's ABI, also used by karaoke) from DJ settings, both pinned by size and SHA-256 in `DjVoicePack`, and the DJ uses the phone's text-to-speech engine until then. Pass `-Pspotishit.bundleDjVoice=true` to bundle the voice and the runtime into the APK instead.
- Dex storage (`spotishit.compressDex`): on by default (`gradle.properties`). The dex files are stored compressed, which makes the phone APK about 10 MB smaller; when extensions run, the app keeps one unpacked copy (18 MB of storage) that all extension processes share. With `-Pspotishit.compressDex=false` the dex files are stored uncompressed and no copy is needed.

## Signing

Release builds are signed with your Android debug key (`~/.android/debug.keystore`), so they install
directly. Official releases are packed more tightly and signed with the project's release key by the maintainers'
`:app:assembleWithDirect` and `:app:phoneTest` tasks, which need that key and the maintainers'
local toolchain; they are not needed to build or test Spotishit yourself.

A build signed with a different key cannot update an installed copy signed by another key.
Uninstall one before installing the other.

## Plugin API

`modules/plugin-host` and the app depend on `com.music.spotui:spotishit-plugin-api`. A copy of the
published artifact is kept in `libs/maven`, so the project builds from a fresh clone. When a
checkout of the plugin API sits next to this repository (`../plugins/spotishit-plugin-api`), its
local Maven repository is used first.

## DJ Voice Files

The optional DJ voice (`-Pspotishit.bundleDjVoice=true`) copies its model files from
`app/dj-voice/`. The files are not part of this repository. Without the property the
voice is left out, and the app can still load a voice pack placed in its `files/dj-voice/`
directory at runtime.

## Legal and Attribution

See `../LICENSE` (AGPL-3.0), `../NOTICE.md`, and `../licenses/`.
