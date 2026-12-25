<!--
Spotishit - an open music player framework.
Copyright (C) 2026 Spotishit contributors.

This file is part of Spotishit and is distributed under the terms of the
GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
the project root. Spotishit is not affiliated with, endorsed by, or
sponsored by any music streaming service.
-->

# Plugin API Changelog

## Host behavior after 1.6.1

No API change. A source plugin that also offers a `library` can have its songs added to playlists and Liked Songs:

- A library item whose extras hold `source_song` = true is played as a source song: the host calls `resolve` of the same plugin with the uri `catalog:<plugin id>/<item id>` instead of `resolveLibraryTrack`.
- `explicit` = true in the extras marks the explicit recording.

## 1.6.1

The wire revision stays at 7, and no parcel layout changes.

- **Quality of library tracks.** The request of `IMusicLibraryProvider.resolveLibraryTrack` carries the listener's quality tier in `PluginContract.Library.EXTRA_QUALITY`. A library with one file per track ignores it. A library that chooses between files names the file it returns in the result's extra `ExtraKeys.MEDIA_CACHE_KEY`, so that the media cache keeps them apart.

## 1.6.0

The wire revision is 7. The host continues to support plugins of earlier revisions.

- **Music libraries.** New capability `library` and sub-interface `IMusicLibraryProvider`: folders, search, streams and pictures of a music library, for example the files on a home server.

## 1.5.0

The wire revision is 6. The host continues to support plugins of earlier revisions.

- **Live radio.** New capability `radio` (`CAP_RADIO`, bit 13) and sub-interface `IRadioProvider`, fetched through `ISpotishitPlugin.getRadioProvider()`, which is appended after every existing method so earlier transaction codes are unchanged. `getRadioHome` returns `RadioSection` rows (stations or genre tags), `searchStations` takes a name and an optional tag in the request bundle (`PluginContract.Radio` keys), and `resolveStation` returns a `RadioStation` with a current stream address just before playback.
- **Host rules.** Spotishit plays only HTTPS stream addresses without user information, reads them without its media cache, and limits each radio call to 12 seconds.
- **Helpers.** `SandboxedExtension.RadioProviderStub` and `SpotishitPluginService.createRadioBinder()`.
- **Tests.** Parcel round trips for `RadioStation` and `RadioSection`.

## 1.1.1

Patch release. The wire revision stays at 2, and no parcel layout changes.

- **Fixed.** `DownloadRequest` read `track` before `requestId`, while `writeToParcel` writes `requestId` first. Every download through a plugin failed with `ClassNotFoundException when unmarshalling` before the plugin received the request. The reader now follows the writer's order. Host and plugins must both be built against 1.1.1: a plugin built against 1.1.0 still reads the request in the wrong order.
- **Tests.** Parcel round-trip tests (Robolectric) cover all 17 parcelables in `com.music.spotui.plugin.api.v1`. Each test checks that the reader consumes every byte the writer produced and that writing the copy again reproduces the original bytes.
- **Build.** `org.robolectric:robolectric:4.14.1` is a test dependency of the API project.

## 1.1.0

The Maven artifact is `com.music.spotui:spotishit-plugin-api:1.1.0`. The wire revision is 2. The host continues to support revision 1. Connect requires revision 2 for its token broker.

- **Playback and cache.** URL streams can carry a read-only intro prefix. Media3 continues from the first unread byte and seeks by absolute position. Plugins can request a bounded prefix write channel to an app-provided media cache. Expired or rejected URLs can be resolved again with the refresh flag.
- **Discovery and settings.** Manifest metadata supplies ordering, network, quality and picker defaults before binding. Plugins can update default priority live. String settings use TEXT. Either Dangerous Mode declaration requests in-process consent.
- **Prefetch and metadata.** The host pushes device conditions at initialization and on changes. The v1.1 prefetch call carries per-batch conditions. The dispatcher fills missing track identity and duration through the app catalog resolver.
- **Connect.** The host can broker short-lived tokens and signal expiry or sign-out. Typed transport calls share the playback delegate. Snapshots carry pause reason and context URI.
- **Picker.** Plugins can expose a package-targeted per-track picker. A save or clear reports an override change for cache invalidation and current-track reload.
- **Build.** All standalone projects use Gradle 8.11.1, AGP 8.10.1, Kotlin 2.3.21, compileSdk 36, minSdk 29 and JVM target 17. Consumers resolve the artifact from the API project's local Maven repository.

See [Architecture](ARCHITECTURE.md) and the [21 change requests](API-CHANGES.md).
