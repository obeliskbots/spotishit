<div align="center">

<img src="docs/assets/logo.png" width="128" alt="Spotishit logo">

# Spotishit

**An open music player framework for Android phones and Android TV.**

A modern Jetpack Compose interface, a gapless playback engine, a studio-grade audio pipeline,
word-synced lyrics and a sandboxed extension host, all in one open-source app.

[![Download](https://img.shields.io/badge/Download-obeliskbots.us-e5484d?style=for-the-badge&logo=android&logoColor=white)](https://obeliskbots.us/spotishit)

![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3ddc84?logo=android&logoColor=white)
![Android TV](https://img.shields.io/badge/Android%20TV-supported-3ddc84?logo=androidtv&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3-7f52ff?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285f4?logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3-ExoPlayer-ff6f00)

[Download](#download) ·
[Screenshots](#screenshots) ·
[Features](#features) ·
[Extensions](#extensions) ·
[Building](#building-from-source) ·
[Contributing](CONTRIBUTING.md) ·
[Legal](#legal)

</div>

---

## Overview

Spotishit is a full-featured music player built as a framework. The app ships the parts every
listener touches: the interface, the playback engine, the audio pipeline, lyrics, the library and a
companion app for Android TV. Where music comes from is decided by **extensions**: small,
independently developed apps that the player hosts in their own sandbox. Users choose which
extensions to install and in which order they are asked.

Spotishit 2.0 is a complete rebuild. Every screen, service and audio stage is ordinary Kotlin and
Java source in this repository, built with Gradle, and released under the GNU Affero General Public
License.

## Screenshots

<p align="center">
  <img src="docs/assets/screenshots/playlist.png" width="19%" alt="A public playlist">
  <img src="docs/assets/screenshots/now-playing.png" width="19%" alt="Now Playing with a looping video backdrop">
  <img src="docs/assets/screenshots/lyrics.png" width="19%" alt="Word-synced lyrics">
  <img src="docs/assets/screenshots/search.png" width="19%" alt="Search and Browse all">
  <img src="docs/assets/screenshots/settings.png" width="19%" alt="Settings">
</p>

<p align="center">
  <img src="docs/assets/screenshots/tv-link.png" width="78%" alt="Spotishit TV, linking a phone">
</p>

## Download

Signed release builds are published at **[obeliskbots.us/spotishit](https://obeliskbots.us/spotishit)**
and on [GitHub Releases](https://github.com/obeliskbots/spotishit/releases), with SHA-256 hashes and the
signing certificate fingerprint. Each release is tagged at the commit it was built from.
The app checks obeliskbots.us for updates and offers new versions from Home.

| Build | Devices |
| --- | --- |
| Phone, 64-bit (`arm64-v8a`) | Almost every Android phone from the last eight years |
| Phone, 32-bit (`armeabi-v7a`) | Older or budget phones with a 32-bit system |
| Android TV, 64-bit (`arm64-v8a`) | Recent Android TV and Google TV devices |
| Android TV, 32-bit (`armeabi-v7a`) | Most streaming sticks and smart TVs, such as Chromecast with Google TV and onn. boxes |

The phone and TV builds need Android 8.0 or later. Phones from the last few years need the 64-bit
build, and recent flagships run only 64-bit apps. Many TVs and streaming sticks run a 32-bit system
even on a 64-bit chip; if the 64-bit TV build does not install, use the 32-bit one.

To use your own build, see
[Building from source](#building-from-source).

## Features

### Playback
- **Instant starts.** Smart Cache keeps the songs you play most ready to start and prepares the
  next song, your queue and the rows on screen ahead of time.
- **Listen together.** Start a Jam and share a link or QR code; everyone hears the same song in sync,
  through the small server in [`server/`](server/).
- **Gapless and crossfade.** A muted standby player prepares the next song, so skips and
  crossfades start without waiting.
- **Autoplay** follows your last songs, avoids what you just heard and changes course when you skip.
- **Smart playlists** fill themselves by rules you choose.
- **Offline first.** Home, Your Library, Liked Songs and saved playlists open without a connection.
  Songs without an offline copy are dimmed, and playback resumes on its own when the connection
  returns.
- **Queue control.** Repeat once or repeat on, smart shuffle with artist spacing, drag-to-reorder
  queue, sleep timer with fade-out, and auto-skip for songs you always skip.
- **Track checks.** Spotishit compares each stream with the catalog length of the song and skips
  wrong recordings.
- **Lossless check.** A FLAC stream is analysed while it plays, and Now Playing labels it
  "Lossless verified", "Hi-Res verified", "Lossy source", "Upsampled", "16-bit audio" or "Not
  confirmed" ("Checking" until the result is known).

### Sound
- 10-band equalizer with a draggable curve and presets, saved per output device (headphones, speaker, car).
- Loudness levelling learned per track, in song or album mode, with Quiet, Normal and Loud targets.
- Speed and pitch per song, per playlist or for all music.
- 24 effect scenes: reverb, compressor, stereo width, crossfeed, 8D panning, vocal remover and more.
- Peak limiter, mono, balance and skip-silence.
- Bit-perfect output: songs reach a USB DAC unchanged through a driver of its own, a music player's
  built-in DAC through exclusive AAudio, or Android 14's bit-perfect mixer.

### Lyrics
- Word-synced lyrics with a renderer ported from Spicy Lyrics.
- Full-screen lyrics with a cover-coloured animated backdrop.
- **Lock screen player**: an optional page above the lock screen with the clock, the controls and the
  current line, lit word by word.
- **Lock screen lyrics**: an optional live wallpaper that shows the current line, lit word by word.

### Interface
- **Looks**: five complete interface styles, including Liquid Glass with real refraction, plus your
  own, shareable as codes.
- Colour themes, AMOLED black, Home glow and seven launcher icons with Android 13 themed icons.
- Drag-to-reorder library in list or grid view, pins, and a customizable Home.
- Customizable seek bar, with Classic Winamp skin import.
- Gestures on the cover and mini player, headset multi-press and selectable notification buttons.
- 22 interface languages.

### Spotishit TV
- A full Android TV app with Home, Search, Library, lyrics and a 10-foot Now Playing screen.
- Encrypted pairing over the local network with a QR code or a 6-digit code.
- Cast from the phone: the TV plays and the phone becomes the remote. The phone can also stream to
  the TV, so the TV needs no setup.
- Settings, themes, extensions and play order sync between devices.

### More
- AI playlists and a DJ mode with vibe, energy and mood controls.
- Several accounts with per-account profiles.
- Backup and restore of every setting to a file or a code.
- Android Auto, with large lyrics that light up word by word.
- Android Automotive OS, for cars that run Android themselves: the car's own media screen shows your library
  and the player ([build it yourself](#android-automotive-os)).
- Per-extension debug console with request journal, test playback and shareable reports.

## Extensions

Extensions supply what the player plays: track matching, streams, downloads, lyrics and remote
devices. Spotishit hosts three kinds:

| Kind | How it runs |
| --- | --- |
| **Sandboxed extensions** (`.sxt`) | Signed bundles that run in an isolated process with no access to the app's storage or memory. Installed from the in-app catalog or from a file. |
| **Plugin apps** | Separate Android apps that talk to Spotishit over a versioned AIDL interface under their own Linux user ID. |
| **Orpheon extensions** | JavaScript extensions in the Orpheon format, installed from a GitHub, GitLab or Codeberg address or a `.zip` file and run in an embedded engine. |

Every extension appears in **Settings → Extensions**. The user decides the order in which extensions
are asked for each quality tier and network (any number of them), and can pin an extension to a
single song. A failing or slow extension never blocks the player: the next one in the order is
asked in parallel after a short delay, and at Lossless the lossless extensions are asked together
and share the background caching, so no single one receives every request.

The extension store's **Top charts** order extensions by how many Spotishit installations listed
them as installed in the last 30 days. To be counted, the app sends the ids of its installed
extensions, a random installation id made on the device and the app version to
`obeliskbots.us/spotishit/api/extensions/inventory`, at most once a day or a minute after the list
changes. No account, song or device details are sent. **Count my extensions in Top charts** in the
store's settings turns the report off; the charts are still shown.

Spotishit does not bundle any content extension in its source. Extensions are separate software,
developed and distributed by their authors under their own licences and terms.

**Writing an extension:** start with the [plugin architecture](docs/plugins/ARCHITECTURE.md), the
[API changelog](docs/plugins/CHANGELOG.md) and the
[extension debugging guide](docs/extension-debugging.md).

## Architecture

```mermaid
flowchart LR
    UI["Compose UI<br/>phone · TV"] --> Player["Playback engine<br/>Media3 · standby · crossfade"]
    Player --> DSP["Audio pipeline<br/>EQ · levelling · effects"]
    Player --> Cache["Smart Cache<br/>predictive · offline"]
    Player --> Host["Plugin host<br/>discovery · consent · dispatch"]
    Host -->|AIDL| Apps["Plugin apps"]
    Host -->|isolated process| SXT["Sandboxed .sxt"]
    Host -->|embedded engine| Orpheon["Orpheon extensions"]
    UI <-->|encrypted LAN| TV["Spotishit TV"]
```

| Module | Purpose |
| --- | --- |
| [`android/app`](android/app) | The application. `mobile`, `tv` and `car` flavors with per-ABI splits. |
| [`android/spotify`](android/spotify) | Catalog and metadata client. |
| [`android/innertube`](android/innertube) | Metadata client for compatible services. |
| [`android/http`](android/http) | The small JSON client that both metadata clients use, on top of OkHttp. |
| [`android/build-logic`](android/build-logic) | Gradle convention plugins and build-time bytecode hooks. |
| [`modules/plugin-host`](modules/plugin-host) | Plugin discovery, verification, consent, sandboxing and dispatch. |
| [`android/libs/maven`](android/libs/maven) | The published Spotishit plugin API, so the project builds on its own. |

## Building from source

**Requirements**

- JDK 21
- Android SDK with `platforms;android-36` and `build-tools;36.0.0`, found through `ANDROID_HOME`
  or `android/local.properties` (`sdk.dir=...`)

**Build**

```bash
git clone https://github.com/obeliskbots/spotishit.git
cd spotishit/android

# Phone APKs (arm64-v8a and armeabi-v7a), minified, signed with your debug key
./gradlew :app:assembleMobileRelease

# Android TV APKs (arm64-v8a and armeabi-v7a)
./gradlew :app:assembleTvRelease

# Android Automotive OS APKs (arm64-v8a and armeabi-v7a)
./gradlew :app:assembleCarRelease
```

The APKs are written to `android/app/build/outputs/apk/<flavor>/release/`. Your build is signed
with your own debug key, so Android treats it as a different publisher from the official release.
Uninstall the official release before you install your own build, or the other way round.

**Test**

```bash
./gradlew testLocal                  # app and catalog unit tests
./gradlew testLocalFull              # also the plugin host
./gradlew testTv                     # Android TV flavor
```

**Options**

| Property | Effect |
| --- | --- |
| `-Pspotishit.bundleDjVoice=true` | Bundles the on-device KittenTTS 2 Pico DJ voice into the `mobile` flavor. The voice files are not part of this repository; see [`android/README.md`](android/README.md). |

More build notes, including targeted test runs, are in [`android/README.md`](android/README.md).

### Android Automotive OS

The `car` build is for cars that run Android themselves (Google built-in), without a phone. Android Auto,
where the phone runs the app, is part of the phone build. The car's own media screen shows the library and
the player, also while driving. Its settings button opens the sign-in and the settings of Spotishit that
work in a car. That is for a parked car only: the page closes when you drive off.

Install the first version with the file browser that is built into the car. Open the arm64 APK there from a USB stick,
or from a phone that is connected to the car. Some makers block this.

The app cannot update itself in a car, as it does on a phone. Install each new version by hand, in the same way as
the first one.

## Credits and inspiration

Many of Spotishit's newer features started as ideas from other open-source projects.
People love the experience they offer, so if you like these features, try the projects they
came from:

- **[BitChord](https://github.com/kushagrasinghx/BitChord)** by Kushagra Singh and contributors
  (GPL-3.0), a YouTube Music client. The Studio lyrics view adapts BitChord's synced-lyrics panel
  (word growth, sweep and glow drawing, pause dots, duet lanes and the lyric clock), and Replay
  (listening statistics, the charts page, story cards, the year story and share posters) is a
  port of BitChord's Replay. The LyricsPlus, BetterLyrics and KuGou lyrics sources follow
  BitChord's providers. Bit-perfect output (the direct USB DAC driver, the built-in DAC and
  Android 14's mixer) is adapted from BitChord, whose driver comes from
  [Mornye](https://github.com/mornyeapp/Mornye) (LGPL-3.0) and uses
  [libusb](https://libusb.info) (LGPL-2.1). BitChord is also the reference for Last.fm and ListenBrainz
  scrobbling, Automix, stats for nerds and casting.
- **[Revera](https://github.com/caruno-git/Revera)** by caruno-git and contributors (GPL-3.0).
  Spotishit's podcasts (show pages, episodes and episode audio) and complete artist
  discographies adapt Revera's catalog requests and show page layout, and lyrics translation
  adapts its whole-song translation request. Revera is also the reference for queue tools.
- **[Spicy EX](https://github.com/amarinne/spicy-ex)** (AGPL-3.0) and
  **[HyperGlow](https://github.com/amarinne/hyperglow)** (GPL-3.0) by amarinne. The look of the
  lyrics in Android Auto and of the lock screen player follows theirs; the code is Spotishit's own.

Code adapted from any of these projects keeps its original credit; the details are in
[NOTICE.md](NOTICE.md) and [`licenses/UPSTREAM.txt`](licenses/UPSTREAM.txt).

## Contributors

Thank you to everyone who sends code and supports the project:

- **[jo2dan94](https://github.com/jo2dan94)** (Jordan): pull requests with fixes across the app, and support for the project
- **[johanneszuch](https://github.com/johanneszuch)**: playlists that were changed on Spotify are shown up to date
- **[kyninie](https://github.com/kyninie)** (NiNi): support for the project
- **[SietzeVliegen](https://github.com/SietzeVliegen)**: songs for which Spotify sends another release, and steadier tests

## Contributing

Bug reports, translations and pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md)
before you start, and [SECURITY.md](SECURITY.md) to report a vulnerability privately. Everyone
taking part is expected to follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Legal

Spotishit is free software: you can redistribute it and modify it under the terms of the
[GNU Affero General Public License version 3](LICENSE). It is distributed in the hope that it will be
useful, but **without any warranty**.

Spotishit is not affiliated with, endorsed by, or sponsored by Spotify AB or any other music
service. All product names and trademarks are the property of their owners and are used only to
identify the services a user chooses to connect. Spotishit does not host or distribute music. Users
are responsible for using it, and any extension they install, in line with the law and with the
terms of the services they connect. See [NOTICE.md](NOTICE.md) for the full notice and upstream
attributions, and [`licenses/`](licenses) for third-party licence texts.

<div align="center">
<sub>Made by O.B.L. and the Spotishit contributors.</sub>
</div>
