# Spotishit Android Gradle Project

## Prerequisites

- JDK 21 (`JAVA_HOME`)
- Android SDK with `platforms;android-36` and `build-tools;36.0.0` (`ANDROID_HOME` or `local.properties`)

## Common Commands

Run these commands from the `android/` directory. Add `--offline` once dependencies are cached locally, and `--configuration-cache` to speed up repeated runs.

```bash
# Mobile app and Spotify unit tests
./gradlew testLocal --configuration-cache

# Full local test suite including modules/plugin-host
./gradlew testLocalFull --configuration-cache

# Android TV flavor unit tests
./gradlew :app:testTvDebugUnitTest --configuration-cache

# Targeted test class
./gradlew :app:testMobileDebugUnitTest --tests '*PlaybackCacheLogicTest' --configuration-cache

# Release builds (R8 shrinking and resource shrinking enabled)
./gradlew :app:assembleMobileRelease :app:assembleTvRelease
```

## Optional Features

- On-device DJ voice (`spotishit.bundleDjVoice`): disabled by default (`gradle.properties`) and always excluded from the `tv` flavor. Without it, the `mobile` flavor ships only the ONNX Runtime Java classes; users can download the KittenTTS 2 Pico voice pack (models plus ONNX Runtime native libraries, pinned by SHA-256 in `DjVoicePack`) from DJ settings, and the DJ uses the phone's text-to-speech engine until then. Pass `-Pspotishit.bundleDjVoice=true` to bundle the pack into the APK instead.

## Signing

Release builds are signed with your Android debug key (`~/.android/debug.keystore`), so they install
directly. Official releases are re-signed with the project's release key by the maintainers'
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
`../app/assets/dj-voice`. The files are not part of this repository. Without the property the
voice is left out, and the app can still load a voice pack placed in its `files/dj-voice/`
directory at runtime.

## Legal and Attribution

See `../LICENSE` (AGPL-3.0), `../NOTICE.md`, and `../licenses/`.
