<!--
Spotishit - an open music player framework.
Copyright (C) 2026 Spotishit contributors.

This file is part of Spotishit and is distributed under the terms of the
GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
the project root. Spotishit is not affiliated with, endorsed by, or
sponsored by any music streaming service.
-->

# Spotishit Plugin Host (`modules/plugin-host`)

Android library module (`com.music.spotui.plugin.host`) implementing the host side of the Spotishit plugin architecture defined in `docs/plugins/ARCHITECTURE.md`.

## Responsibilities

- **Discovery (`discovery`)**: Queries `PackageManager` for services exporting `com.music.spotishit.action.PLUGIN`, validates `<meta-data>` contracts, extracts APK signing certificate SHA-256 digests, checks API version compatibility (`ApiCompatibilityChecker`), and observes package install/update/remove broadcasts (`PackageChangeMonitor`) without polling.
- **Trust & Consent (`trust`)**: Persists per-plugin enablement and user approvals keyed by `(packageName, signingCertSha256)` in private `SharedPreferences`, tracks Dangerous Mode opt-in grants with timestamps, and automatically revokes both sandboxed and dangerous approvals if a plugin's signing certificate changes.
- **Lazy Binding (`binding`)**: Binds plugin services lazily on first use (`BIND_AUTO_CREATE`), verifies `ISpotishitPlugin.getPluginInfo` and `initialize`, unbinds after an idle timeout when no active leases are held, links `IBinder.DeathRecipient` with exponential backoff reconnect, enforces per-operation timeouts from Section 7.2, supports coroutine cancellation, and guards against Binder IPC on the Android main thread (`MainThreadGuard`).
- **Provider Registry & Dispatch (`registry`, `dispatch`)**: Maintains ordered provider lists per capability (`MATCH`, `STREAM`, `DOWNLOAD`, `LYRICS`, `CONNECT`) and per quality tier (`128`, `320`, `lossless`, `hires`, `atmos`), integrates built-in host sources via the opaque `BuiltInProvider` interface, implements pinned-track non-fallback semantics, handles error-code fallbacks (`ERROR_RATE_LIMITED` cooldowns, `ERROR_ACCOUNT_SUSPENDED` auto-disable, `ERROR_AUTH_REQUIRED` events, `ERROR_QUALITY_UNAVAILABLE` Atmos/Hi-Res to Lossless fallback), staging-FD downloads with a 180 s progress watchdog, and epoch-based prefetch coalescing.
- **Media3 Stream Bridging (`media`)**: Bridges `StreamResult` payloads to Media3 `1.10.1` via `ParcelFileDescriptorDataSourceFactory` (both `TRANSPORT_PIPE_FD` and `TRANSPORT_SEEKABLE_FD`), `HeaderInjectingHttpDataSourceFactory` (`TRANSPORT_URL`), and `PluginStreamBridge`.
- **Host Callbacks & Playback Observer Fan-Out (`callback`)**: Provides capability-checked `HostCallbackImpl` instances (`CAP_PLAYBACK_OBSERVER`, `CAP_REMOTE_CONTROL`) and `PlaybackObserverFanOut` with opt-in-only subscriptions and rate-limited progress updates.
- **Dangerous Mode Loader (`dangerous`)**: Validates explicit Dangerous Mode consent and loads `DangerousPluginEntry` via a dedicated `PathClassLoader` (`AndroidDangerousClassLoaderFactory`), passing the host's `SpotishitDangerousHost` implementation, with a process-start off switch and restart detection. User-facing disclosure strings reside in `src/main/res/values/strings.xml`.
- **Device Conditions (`conditions`)**: Event-driven `DeviceConditionsProvider` monitoring network type, metered state, Data Saver, Battery Saver, and interactive screen state to gate speculative prefetching and populate plugin hints.

## Building Standalone

Requires JDK 21 and Android SDK (`compileSdk 36`, `minSdk 29`). The module is normally built as part of the `android/` project, which resolves the plugin API from `android/libs/maven`. Run its tests from there with `./gradlew :plugin-host:testDebugUnitTest`.

```bash
./gradlew assembleDebug testDebugUnitTest
```

## Integrating into `android/`

1. Include `modules/plugin-host` as a subproject or composite build, and add a Maven repository that serves `com.music.spotui:spotishit-plugin-api` (for example `android/libs/maven`) to the app's dependency repositories.

2. **Host implementations provided by the app**:
   - Implement `BuiltInProvider` for app-provided playback, downloads and lyrics.
   - Implement `PlaybackControlDelegate` to execute `RemoteCommand` actions and supply `PlaybackSnapshot` from the player service.
   - Supply a catalog metadata resolver for missing ISRC and duration, a `ServiceAccessTokenBroker` for authorized service access, and a `MediaCacheWarmer` if the app accepts prefix writes.
   - Implement `SpotishitDangerousHost` (`EngineTransportHost`, `WebPlaybackCoordinator`, `HostUiEnvironment`) if Dangerous Mode plugins are supported.

3. **Lifecycle & playback wiring**:
   - Create one `PluginHost` instance scoped to the `Application` (for example via Hilt `@Singleton`), call `pluginHost.start()` after startup, and `pluginHost.close()` on teardown.
   - Forward ExoPlayer/Media3 state transitions, queue updates, and position discontinuities to `pluginHost.observerFanOut` and `pluginHost.dispatcher.notifyLocalTrackPlayback(snapshot)`.
   - On playback resolution, call `pluginHost.dispatcher.resolvePlayback(track, interactiveTap, pinnedProviderId)` and bridge the resulting `StreamResult` with `pluginHost.streamBridge.bridge(...)` into a Media3 `MediaItem` + `DataSource.Factory`.
   - Build Settings → Plugins and `DangerousModeConsentActivity` around `pluginHost.catalog.plugins`, `pluginHost.trustStore`, `pluginHost.orderingStore`, `pluginHost.dangerousLoader`, and the disclosure strings in `@string/spotishit_plugin_dangerous_*`.

## License

Distributed under the GNU Affero General Public License version 3. See `LICENSE` and `NOTICE.md` in the repository root.
