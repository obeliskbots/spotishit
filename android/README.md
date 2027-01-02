# Spotishit Android Gradle Project

## Prerequisites

- JDK 21 (`JAVA_HOME`)
- Android SDK with `platforms;android-36` and `build-tools;36.0.0` (`ANDROID_HOME` or `local.properties`)

## Common Commands

Run these commands from the `android/` directory. The configuration cache is enabled in
`gradle.properties`; add `--offline` once dependencies are cached locally. Keep the Gradle daemon
running between commands: the first build in a new daemon is noticeably slower.

```bash
# Unit tests of the phone app and the catalog; testLocalFull also those of modules/plugin-host
./gradlew testLocal
./gradlew testLocalFull

# Unit tests of the TV app
./gradlew testTv

# Only the tests closest to the sources changed since the last run, for a few seconds
./gradlew testChanged

# A single class, and measurements that are skipped by default (--rerun: also when nothing has changed)
./gradlew :app:testMobileQuickUnitTest --tests '*PlaybackCacheLogicTest' --rerun
SPOTISHIT_BENCHMARKS=1 ./gradlew :app:testMobileQuickUnitTest --tests '*FeedSnapshotCacheTest' --rerun
SPOTISHIT_BENCHMARKS=1 ./gradlew :app:testMobileQuickUnitTest --tests '*CountSimulatorTest' --rerun

# Quick phone and TV APKs in ../out-share for trying a change on a device: release code without R8, with
# the baseline profile, signed with the debug key unless the maintainers' update key is present
./gradlew :app:deploy testChanged
./gradlew :app:phone

# The same for a car that runs Android itself (Android Automotive OS)
./gradlew :app:car

# Release builds (R8 shrinking and resource shrinking enabled)
./gradlew :app:assembleMobileRelease :app:assembleTvRelease :app:assembleCarRelease

# Lint, which release builds do not run
./gradlew :app:lintMobileRelease
```

The first four commands run a test class only when it can end differently from the last time: a Java agent
(`tools/test-records`) records which methods and files each test class uses, and a class that passed is left
out until one of them or a library changes, or a week has gone by. The TV run also accepts what passed for the
phone where both apps are the same. `-Pspotishit.tests=all` runs every test, as do `:app:testMobileQuickUnitTest`
and the other test tasks of the Android Gradle plugin.

Builds are set up to take 4 to 9 GB (`gradle.properties`, `LightBuilds.kt` in `build-logic`), and the
daemons give most of it back some seconds after a build.

## Optional Features

- Spicy Lyrics catalog access: the build ships a publishable client key in `app/src/main/assets/spicy/provider.json`, so the catalog works out of the box. `SPOTISHIT_SPICY_LYRICS_CLIENT_KEY` replaces it at build time, and listeners can paste their own key in the lyrics settings. Public lyrics sources remain available without a key.
- Last.fm (scrobbling and the Replay genre chart): needs an application key and shared secret from https://www.last.fm/api/account/create. Put them in `android/local.properties` (not committed) as `lastfm.apiKey=` and `lastfm.secret=`, or pass `-Pspotishit.lastfmApiKey=` and `-Pspotishit.lastfmSecret=` (for example from `~/.gradle/gradle.properties`). Both default to empty; the app then hides Last.fm sign-in and the genre chart. ListenBrainz needs no build setting: listeners paste their own user token in Settings > Account > Scrobbling.
- On-device DJ voice (`spotishit.bundleDjVoice`): disabled by default (`gradle.properties`) and always excluded from the `tv` flavor. Without it, the `mobile` flavor ships only the ONNX Runtime Java classes; users can download the Supertonic 3 voice pack (the converted model files) and the ONNX Runtime pack (native libraries for the device's ABI, also used by karaoke) from DJ settings, both pinned by size and SHA-256 in `DjVoicePack`, and the DJ uses the phone's text-to-speech engine until then. Pass `-Pspotishit.bundleDjVoice=true` to bundle the voice and the runtime into the APK instead.
- Dex storage (`spotishit.compressDex`): on by default (`gradle.properties`). The dex files are stored compressed, which makes the phone APK about 10 MB smaller; when extensions run, the app keeps one unpacked copy (18 MB of storage) that all extension processes share. With `-Pspotishit.compressDex=false` the dex files are stored uncompressed and no copy is needed.

## Signing

Release builds are signed with your Android debug key (`~/.android/debug.keystore`), so they install
directly. Official releases are packed more tightly and signed with the project's release key by the
maintainers' `:app:publicRelease` task; `:app:phoneTest` and `:app:tvTest` sign test builds of the same
code. These tasks need that key and the maintainers' local toolchain; they are not needed to build or
test Spotishit yourself.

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
