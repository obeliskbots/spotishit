<!--
Spotishit - an open music player framework.
Copyright (C) 2026 Spotishit contributors.

This file is part of Spotishit and is distributed under the terms of the
GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
the project root. Spotishit is not affiliated with, endorsed by, or
sponsored by any music streaming service.
-->

# Plugin API v1.1 Change Requests

This log records how v1.1 addresses each of the 21 requests. See the architecture for application integration contracts.

## From the Monochrome plugin

1. **Intro prefix on `StreamResult`.** Optional `ParcelFileDescriptor` and byte count for a cached opening segment, so the host can start playback from the plugin's cache and continue over HTTP for the rest of the track and for seeks. **Done.** Added a read-only URL prefix FD and byte count. The Media3 bridge handles seeks and HTTP continuation.
2. **Device condition hints in `PluginContract.ExtraKeys`.** Standard keys for battery saver, metered network, Data Saver, screen off and preload permission, sent on `initialize` and again whenever they change. Plugins then avoid querying system services themselves. **Done.** Standardized host condition keys and live condition notifications.
3. **Host guarantee for `TrackDescriptor` fields.** The host resolves `isrc` and `durationMs` before calling match, prefetch, download and lyrics methods. **Done.** Added app-supplied identity completion before match, prefetch, download and lyrics dispatch.
4. **Text setting type.** A `SettingType.TEXT` for user-editable values such as a custom endpoint URL. **Done.** Added TEXT settings and Monochrome endpoint editing.

## From build verification

5. **Shared build output.** Each plugin compiles `spotishit-plugin-api` through `includeBuild`, which writes into the API project's own `build/` folder. Concurrent plugin builds can collide. Publish the API to a local Maven repository (`publishToMavenLocal` or a repository folder inside the API project) and have plugins depend on the published artifact. **Done.** Published 1.1.0 to the API project repo directory. All six consumers use it.

## From the Spotify Connect plugin

6. **Access-token broker.** `IHostCallback.requestServiceAccessToken(forceRefresh)` plus expiry and sign-out notifications, so a plugin that acts on the user's behalf gets a short-lived token from the host and never handles credentials. The plugin currently reads a placeholder key (`spotishit.auth.spotify_access_token`) behind its `SpotifyTokenProvider` interface. **Done.** Added a consent-scoped token broker and credential-free expiry and sign-out notifications.
7. **Remote command execution on the host.** `IPlaybackHostControl` needs typed support for play (with context and offset), transfer, shuffle, repeat and queue alignment. Today the commands are parsed and forwarded, but the host side is not defined. **Done.** Appended typed play, transfer, shuffle, repeat and queue alignment calls.
8. **Pause reason on `PlaybackSnapshot`.** A typed field (user, audio focus loss, end of queue, error) instead of the placeholder extra `spotishit.playback.pause_reason`, and a standard `CONTEXT_URI`. **Done.** Added typed pause reasons and the shared context URI.

## From an earlier lossless source plugin (since removed)

9. **Live priority updates.** A way for a plugin to change its default priority after a settings change (for example Atmos-first ordering), instead of relying on `PluginInfo.defaultPriority` being re-read. **Done.** Live priority changes update provider ordering without rebinding.
10. **Device condition hints** (same request as item 2): preload enabled, metered network, power save mode, and the user's allowances for prefetching on metered networks and in battery saver. **Done.** Included preload and metered-network and Battery Saver permissions in host hints.
11. **Host media cache warming.** An optional contract for plugins to place the first bytes of a stream into the host's playback cache (byte-range prefetch hint or a cache write channel), which item 1 also needs. **Done.** Added a bounded cache-prefix write contract.

## From the YouTube plugin

12. **Picker activity contract.** A manifest key and capability for a per-track candidate picker, standard intent extras carrying a `TrackDescriptor`, and a result or notification when the user saves or clears an override, so the host invalidates cached streams and reloads the current track. **Done.** Added picker capability and metadata, result handling and override change callbacks.
13. **Stream refresh hint.** Document `spotishit.stream.force_refresh` in `TrackDescriptor.extras` for re-resolving after an expired or rejected stream URL. **Done.** Added FORCE_STREAM_REFRESH and same-provider re-resolution.
14. **Device conditions on `PrefetchHint`** (same request as items 2 and 10). **Done.** Added condition bundles to v1.1 prefetch dispatch.

## Build consistency

15. **One toolchain for all plugin repositories.** The plugins currently mix AGP 8.4.2 / Kotlin 2.2.0 with newer versions. Align them with `android/` (Gradle 8.11.1, AGP 8.10.1, Kotlin 2.3.21, compileSdk 36, minSdk 29) when the API revision lands. **Done.** Aligned the seven Gradle projects and their shared libraries.

## From the plugin host library (documentation fixes)

16. `ARCHITECTURE.md` section 9.2 names `getHostControl(): DangerousPlaybackControl`; the API defines `getPlaybackControl(): IPlaybackHostControl`. Fix the document. **Done.** Documented getPlaybackControl and IPlaybackHostControl.
17. Dangerous mode is declared twice (the `DANGEROUS_MODE` meta-data flag and the `dangerous_in_process` capability). Keep one, or define precedence. **Done.** Defined either Dangerous Mode declaration as an in-process request.
18. Manifest meta-data for pre-bind ordering (default priority, network support) and declared quality tiers (`PluginInfo.supportedQualities` plus a manifest key), so per-quality ordering has defaults before a plugin is bound. **Done.** Added manifest defaults and bound quality tiers.
19. Section 6.1 omits the `hires` quality that `PluginContract.Quality.HIRES` defines. **Done.** Documented hires as a requested tier.
20. Specify the `hostConfig` keys passed to `initialize` (locale, app version, allowed network type, device conditions from items 2, 10 and 14). **Done.** Documented the initialize configuration keys.
21. Section 3.1 says target API 34; the framework builds with compileSdk 36 and minSdk 29. **Done.** Documented compileSdk 36 and minSdk 29 (since December 2026 the framework runs from API 26, the plugin API still says 29).

## Patch 1.1.1 (not one of the 21 requests)

22. **`DownloadRequest` reader order.** `writeToParcel` writes `requestId` first, but the CREATOR read `track` first, so every plugin download failed when unmarshalling the request. **Done.** The reader now reads `requestId` first. The writer and the wire order are unchanged. Parcel round-trip tests cover all 17 parcelables in `com.music.spotui.plugin.api.v1`.
