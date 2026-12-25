<!--
Spotishit - an open music player framework.
Copyright (C) 2026 Spotishit contributors.

This file is part of Spotishit and is distributed under the terms of the
GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
the project root. Spotishit is not affiliated with, endorsed by, or
sponsored by any music streaming service.
-->

# Spotishit Plugin Architecture

## 1. Overview

Spotishit is an Android music player framework (`com.music.spotishit`, Java/Kotlin namespace `com.music.spotui`) consisting of a user interface, local playback engine, audio DSP pipeline, offline download manager, and plugin host. Content sources, remote playback integrations, and alternative web-player engines are provided by external plugins distributed as separate Android applications (APKs) from independent repositories.

This architecture replaces tightly coupled built-in source implementations with a versioned plugin contract while keeping the host core clean:

1. **Sandboxed mode (default):** Each plugin runs as a separate installed Android APK under its own Linux UID and OS process. Communication with Spotishit crosses process boundaries strictly through versioned AIDL Binder interfaces, `ParcelFileDescriptor` byte streams/pipes, and explicit `Intent` launches.
2. **Dangerous mode (explicit opt-in per plugin):** A plugin that declares it requires in-process execution (for example, to host an embedded browser runtime sharing audio focus and playback telemetry inside the Spotishit process) can be loaded into Spotishit's process via an isolated `ClassLoader` only after explicit user consent on a dedicated warning screen.

The host also accepts sources that are part of the app (`BuiltInProvider`). They take part in matching, playback and downloads through the same dispatcher and the same user-defined order as plugins. Direct is always registered. `BuiltInYouTube` registers a YouTube source while the license service declines Direct on the device and the YouTube plugin is not installed, so that such a device has a source without any plugin; installing the plugin removes it again.

---

## 2. Design Goals and Boundaries

- **Process isolation by default:** Faults, crashes, network retries, or native dependencies in content plugins must not destabilize the Spotishit player process unless the user explicitly enables Dangerous Mode for a specific plugin.
- **Zero reflection into host internals for sandboxed plugins:** Sandboxed plugins have no access to Spotishit memory, `SongPlayer`, `ExoPlayer`, `SharedPreferences`, or internal `filesDir`.
- **Host-owned playback and storage:** Spotishit owns ExoPlayer rendering, DSP (`SoundProcessor`), local audio cache, queue management, per-network gating (`Wi-Fi` / `Cellular`), per-track source pinning, and final download persistence (`DownloadCache`). Plugins supply track matches, stream descriptors or file descriptors, downloaded bytes written to a host-supplied `ParcelFileDescriptor`, lyrics, declarative settings, or remote device state.
- **Neutral interoperability:** Plugin discovery and IPC contracts describe observable capability boundaries (metadata matching, URL/FD resolution, playback state notifications, remote transport control) without coupling Spotishit to third-party service internals.

---

## 3. Discovery and Manifest Contract

### 3.1 Package Visibility (Android 11+ / API 30+)

Spotishit builds with `compileSdk 36` and `minSdk 26`. For package visibility, the host and plugins declare `<queries>` entries in `AndroidManifest.xml`:

**Host (`com.music.spotishit`) manifest:**
```xml
<queries>
    <intent>
        <action android:name="com.music.spotishit.action.PLUGIN" />
    </intent>
</queries>
```

**Plugin manifest:**
```xml
<queries>
    <package android:name="com.music.spotishit" />
</queries>
```

### 3.2 Plugin Service Declaration

Each plugin exposes an exported `<service>` with an `<intent-filter>` for `com.music.spotishit.action.PLUGIN` and `<meta-data>` tags describing its static identity before Spotishit ever binds to it:

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="org.example.spotishit.plugin">

    <uses-permission android:name="com.music.spotishit.permission.PLUGIN" />
    <uses-permission android:name="android.permission.INTERNET" />

    <queries>
        <package android:name="com.music.spotishit" />
    </queries>

    <application ...>
        <service
            android:name=".ExamplePluginService"
            android:exported="true">
            <intent-filter>
                <action android:name="com.music.spotishit.action.PLUGIN" />
            </intent-filter>

            <meta-data
                android:name="com.music.spotishit.plugin.ID"
                android:value="org.example.sine" />
            <meta-data
                android:name="com.music.spotishit.plugin.NAME"
                android:value="Example Tone Source" />
            <meta-data
                android:name="com.music.spotishit.plugin.DESCRIPTION"
                android:value="Plays a bundled royalty-free tone for any matched track." />
            <meta-data
                android:name="com.music.spotishit.plugin.AUTHOR"
                android:value="Example Author" />
            <meta-data
                android:name="com.music.spotishit.plugin.API_VERSION"
                android:value="2" />
            <meta-data
                android:name="com.music.spotishit.plugin.MIN_HOST_API_VERSION"
                android:value="1" />
            <meta-data
                android:name="com.music.spotishit.plugin.CAPABILITIES"
                android:value="media_match,media_stream,settings_schema" />
            <meta-data
                android:name="com.music.spotishit.plugin.DANGEROUS_MODE"
                android:value="false" />
        </service>
    </application>
</manifest>
```

### 3.3 Manifest `<meta-data>` Reference

| Metadata Key | Type | Required | Description |
| --- | --- | --- | --- |
| `com.music.spotishit.plugin.ID` | `String` | Yes | Globally unique stable identifier (reverse-DNS recommended, e.g. `com.music.spotui.plugin.monochrome`). |
| `com.music.spotishit.plugin.NAME` | `String` | Yes | Human-readable display name shown in Spotishit Settings and Now Playing source labels. |
| `com.music.spotishit.plugin.DESCRIPTION` | `String` | No | Short factual description shown in the plugin manager list and approval dialog. |
| `com.music.spotishit.plugin.AUTHOR` | `String` | No | Author or organization string. |
| `com.music.spotishit.plugin.API_VERSION` | `int` | Yes | Wire revision (`1` for v1, `2` for v1.1). |
| `com.music.spotishit.plugin.MIN_HOST_API_VERSION` | `int` | No | Minimum host API version required (defaults to `1`). |
| `com.music.spotishit.plugin.CAPABILITIES` | `String` | Yes | Comma-separated capability tokens (see Section 3.4) used to inspect a plugin before binding. |
| `com.music.spotishit.plugin.DANGEROUS_MODE` | `boolean` | No | `true` if the plugin requests in-process loading. Defaults to `false`. Either this flag or `dangerous_in_process` requests in-process mode, including when the flag is explicitly false. |
| `com.music.spotishit.plugin.DANGEROUS_ENTRY` | `String` | If dangerous | Fully qualified class name implementing `DangerousPluginEntry`. |
| `com.music.spotishit.plugin.DANGEROUS_REASON` | `String` | If dangerous | Plain-language explanation displayed on the Dangerous Mode warning screen. |
| `com.music.spotishit.plugin.SETTINGS_ACTION` | `String` | No | Intent action for an exported or package-targeted plugin settings `Activity`. |
| `com.music.spotishit.plugin.AUTH_ACTION` | `String` | No | Intent action for a plugin-owned sign-in/authentication `Activity`. |
| `com.music.spotishit.plugin.DEFAULT_PRIORITY` | `int` | No | Pre-bind default priority. Higher values run earlier, after user ordering. Defaults to `100`. |
| `com.music.spotishit.plugin.SUPPORTS_WIFI` | `boolean` | No | Pre-bind Wi-Fi eligibility. Defaults to `true`. |
| `com.music.spotishit.plugin.SUPPORTS_CELLULAR` | `boolean` | No | Pre-bind cellular eligibility. Defaults to `true`. |
| `com.music.spotishit.plugin.SUPPORTED_QUALITIES` | `String` | No | Comma-separated requested tiers, such as `lossless,hires`. An empty list permits every tier. |
| `com.music.spotishit.plugin.PICKER_ACTION` | `String` | With picker | Intent action for the exported track picker in the plugin package. |

### 3.4 Capability Tokens and Bitmask

Manifest `CAPABILITIES` tokens map 1:1 to bit flags in `PluginContract.Capability` and `PluginInfo.capabilities`:

| Token | Bit Flag Constant | Bit | Meaning |
| --- | --- | --- | --- |
| `media_match` | `CAP_MEDIA_MATCH` | `1 << 0` | Resolves track metadata (`ISRC`, Spotify ID, title/artist/duration) to a provider match. |
| `media_stream` | `CAP_MEDIA_STREAM` | `1 << 1` | Resolves a playable audio stream (`URL + headers` or `ParcelFileDescriptor` pipe/file). |
| `prefetch` | `CAP_PREFETCH` | `1 << 2` | Accepts speculative warm-up/intro prefetch hints for visible lists and upcoming queue items. |
| `download` | `CAP_DOWNLOAD` | `1 << 3` | Writes offline audio files into a host-supplied writable `ParcelFileDescriptor`. |
| `lyrics` | `CAP_LYRICS` | `1 << 4` | Fetches plain, line-synced, or syllable-synced lyrics. |
| `connect_devices` | `CAP_CONNECT_DEVICES` | `1 << 5` | Reports remote Connect devices and handles playback transfer/pause on remote endpoints. |
| `playback_observer` | `CAP_PLAYBACK_OBSERVER` | `1 << 6` | Subscribes (opt-in) to host playback state, position, and queue updates via `IPlaybackObserver`. |
| `remote_control` | `CAP_REMOTE_CONTROL` | `1 << 7` | Dispatches remote transport commands (`play`, `pause`, `seek`, `skip`, `transfer`) to `IPlaybackHostControl`. |
| `settings_schema` | `CAP_SETTINGS_SCHEMA` | `1 << 8` | Exposes declarative settings items rendered natively by Spotishit. |
| `settings_activity` | `CAP_SETTINGS_ACTIVITY` | `1 << 9` | Provides a plugin-owned settings `Activity` launched by explicit `Intent`. |
| `auth_activity` | `CAP_AUTH_ACTIVITY` | `1 << 10` | Provides a plugin-owned sign-in/account `Activity` launched by explicit `Intent`. |
| `dangerous_in_process` | `CAP_DANGEROUS_IN_PROCESS` | `1 << 11` | Requests Dangerous Mode classloading into the Spotishit process. |
| `picker_activity` | `CAP_PICKER_ACTIVITY` | `1 << 12` | Exposes a per-track picker Activity and override results. |
| `radio` | `CAP_RADIO` | `1 << 13` | Lists live radio stations through `IRadioProvider` (API 1.5, wire revision 6). Spotishit plays the returned HTTPS stream itself. |

### 3.5 Discovery Lifecycle

1. Spotishit queries `PackageManager.queryIntentServices(Intent(ACTION_PLUGIN), GET_META_DATA)` on startup and on `ACTION_PACKAGE_ADDED` / `ACTION_PACKAGE_CHANGED` / `ACTION_PACKAGE_REMOVED`.
2. For each resolved `ResolveInfo`, Spotishit reads static manifest `<meta-data>`, computes the APK signing certificate SHA-256 via `PackageManager.GET_SIGNING_CERTIFICATES`, and checks compatibility (`API_VERSION` and `MIN_HOST_API_VERSION`).
3. **Unapproved plugins are never bound.** They appear in **Settings → Plugins** in a *Pending approval* state showing package name, developer-declared capabilities, and signing fingerprint.
4. Once approved (and enabled), Spotishit binds the service (`BIND_AUTO_CREATE`), verifies `ISpotishitPlugin.getPluginInfo(HOST_API_VERSION)`, calls `initialize(hostConfig, hostCallback)`, and caches sub-interface binders (`IMediaSourcePlugin`, `IDownloadProvider`, `ILyricsProvider`, `IConnectPlugin`, `IPluginSettingsProvider`, and from API 1.5 `IRadioProvider`) matching declared capabilities.

---

## 4. Permissions and Trust Model

### 4.1 Custom Signature-less Permission

Android `signature` protection level prevents independently signed third-party APKs from binding or sharing permissions with Spotishit. Therefore, Spotishit defines custom `normal` permissions:

```xml
<permission
    android:name="com.music.spotishit.permission.PLUGIN"
    android:protectionLevel="normal" />

<permission
    android:name="com.music.spotishit.permission.PLUGIN_DANGEROUS"
    android:protectionLevel="normal" />
```

Because `protectionLevel="normal"` is granted at install time without prompting, Android permissions alone do not enforce trust. Trust is enforced symmetrically by both sides:

### 4.2 Host-Side Enforcement (Spotishit)

1. **Package + Signing Certificate Allowlist:** Approval is keyed by `(packageName, signingCertSha256)`. If an installed plugin's signing certificate changes across an update, its approval is automatically revoked and must be re-approved by the user.
2. **Bound Capability Filtering:** Spotishit only exposes `IPlaybackHostControl` or registers `IPlaybackObserver` if the approved plugin explicitly declared `remote_control` or `playback_observer` and the user approved those capabilities.
3. **File Descriptor Isolation:** For stream pipes and downloads, Spotishit never exposes filesystem paths inside `filesDir` or `cacheDir`; it passes a `ParcelFileDescriptor` with the minimum required access mode (write-only for downloads, read end kept by ExoPlayer for stream pipes).

### 4.3 Plugin-Side Enforcement (`SpotishitPluginService`)

`spotishit-plugin-api` provides `SpotishitPluginService`, which checks `Binder.getCallingUid()` on incoming root and guarded interface transactions:

1. Resolves packages associated with `callingUid` via `PackageManager.getPackagesForUid(callingUid)`.
2. Rejects any caller that does not own `com.music.spotishit`.
3. Verifies `com.music.spotishit`'s signing certificate digest against `PluginContract.HOST_SIGNING_CERT_SHA256` (`afd8e5082cd64cd42e6d32b7d3ab639c2cd81111cccd5d70c35a21311050476f`). Debug builds of a plugin may optionally allow additional developer-configured host package/signature pins for testing local Spotishit builds.

---

## 5. Versioning and Compatibility Rules

- `PluginContract.API_VERSION` is a monotonically increasing integer (`1` in v1 and `2` in v1.1). The host supports revision `1` and later plugins whose minimum host revision is `2` or lower.
- **Negotiation:**
  - Host passes `hostApiVersion` into `ISpotishitPlugin.getPluginInfo(hostApiVersion)`.
  - Plugin declares `apiVersion` (target) and `minHostApiVersion`.
  - Compatibility holds when:
    `plugin.minHostApiVersion <= HOST_API_VERSION && plugin.apiVersion >= HOST_MIN_SUPPORTED_API_VERSION`.
- **Wire Evolution Within `v1`:**
  - Existing AIDL transaction IDs and `Parcelable` field orders in `com.music.spotui.plugin.api.v1` are **frozen** once published.
  - New AIDL transactions follow the original methods. Optional fields on existing parcelables travel in their original trailing `Bundle extras`, preserving field order and object boundaries. `PrefetchHint` has no v1 wire bundle, so the appended `prefetchWithConditions` transaction carries it separately. The host uses the original prefetch method for revision 1.
  - Breaking interface changes must be introduced in a new versioned package (`com.music.spotui.plugin.api.v2`) rather than mutating `v1` methods or field layouts.

---

## 6. AIDL Interfaces and Parcelable Data Model

All AIDL contracts reside in package `com.music.spotui.plugin.api.v1`.

### 6.1 Parcelable Types

#### `PluginInfo`
Describes a bound plugin returned by `getPluginInfo(int hostApiVersion)`.
- `String pluginId`
- `String displayName`
- `String versionName`
- `long versionCode`
- `String author`
- `String description`
- `int apiVersion`
- `int minHostApiVersion`
- `int capabilities` (bitmask from `PluginContract.Capability`)
- `boolean dangerousModeRequested`
- `String dangerousModeReason`
- `int defaultPriority` (hint for source ordering; higher runs earlier when unpinned)
- `boolean supportsWifi`
- `boolean supportsCellular`
- `String settingsActivityAction` (nullable)
- `String authActivityAction` (nullable)
- `Bundle extras`
- `List<String> supportedQualities` and nullable `String pickerActivityAction` (v1.1, carried in extras)

The registry uses manifest defaults before binding and bound values afterward. A nonempty bound quality list takes precedence over the legacy `spotishit.plugin.quality_tiers` extra and then the manifest list. Live priority updates take effect on subsequent requests. Saved user ordering takes precedence.

#### `PluginStatus`
Runtime health and display status.
- `boolean ready`
- `boolean authenticated`
- `String statusText` (e.g., `"Connected"`, `"Sign-in required"`, `"Suspended"`)
- `String nowPlayingLabel` (default badge text when playing from this plugin)
- `int badgeLevel` (`0=NEUTRAL`, `1=OK`, `2=WARN`, `3=ERROR`)
- `Bundle extras`

#### `PluginError`
Structured error payload (Section 8).
- `int code`
- `String message`
- `boolean retryable`
- `long retryAfterMs`
- `String userMessage`
- `Bundle extras`

#### `TrackDescriptor`
Canonical track identity assembled by Spotishit for matching, streaming, downloads, and lyrics. The dispatcher asks the app-provided metadata resolver for missing ISRC or duration before matching, prefetching, downloading, and fetching lyrics. If the catalog lacks either value, the existing null or zero sentinel remains.
- `String spotishitTrackId` (internal key or URI)
- `String spotifyTrackId` (22-character Base62 ID, nullable)
- `String isrc` (12-character ISRC, nullable)
- `String title`
- `List<String> artists`
- `String album` (nullable)
- `long durationMs` (`0` if unknown)
- `boolean explicitTrack`
- `String uri` (e.g. `spotify:track:...`, nullable)
- `String preferredQuality` (`"128"`, `"320"`, `"lossless"`, `"hires"`, `"atmos"`)
- `int networkType` (`0=UNKNOWN`, `1=WIFI`, `2=CELLULAR`)
- `boolean pinned` (`true` when the user pinned this song to this plugin)
- `Bundle extras`

#### `MatchResult`
Result of `IMediaSourcePlugin.matchTrack`.
- `boolean matched`
- `String providerTrackId` (plugin-internal identifier)
- `String matchedTitle`
- `List<String> matchedArtists`
- `long matchedDurationMs`
- `String matchedIsrc`
- `int confidence` (`0` to `100`)
- `String qualityTier` (`"128"`, `"320"`, `"lossless"`, `"hires"`, `"atmos"`)
- `String displayLabel`
- `PluginError error` (nullable)
- `Bundle extras`

The dispatcher compares `matchedTitle`, `matchedArtists` and `matchedIsrc` with the requested track
(`RecordingIdentity`). When they name another recording, such as a cover, a live version or another
artist's song, the answer counts as `ERROR_NOT_FOUND` and the next source is asked. Empty fields are not
judged, and neither are songs the listener pinned to the plugin.

#### `HeaderEntry`
- `String name`
- `String value`

#### `AudioMetadata`
Stream/file audio characteristics for Now Playing labels and download metadata.
- `String mimeType` (e.g. `"audio/flac"`, `"audio/mp4"`, `"audio/webm"`)
- `String container` (e.g. `"flac"`, `"m4a"`, `"mp3"`, `"webm"`)
- `String codec` (e.g. `"flac"`, `"eac3_joc"`, `"aac"`, `"opus"`)
- `int bitrateKbps` (`0` if unknown)
- `int bitDepth` (e.g. `16`, `24`, or `0`)
- `int sampleRateHz` (e.g. `44100`, `48000`, `176400`, or `0`)
- `int channels` (e.g. `2`, `6`)
- `String qualityLabel` (e.g. `"24-bit/176.4 kHz"`, `"Dolby Atmos"`)
- `boolean lossless`
- `boolean spatial`
- `long contentLengthBytes` (`-1` if unknown)

#### `StreamResult`
Result of `IMediaSourcePlugin.resolveStream`.
- `int status` (`0=OK`, `1=NOT_FOUND`, `2=AUTH_REQUIRED`, `3=ERROR`)
- `int transportType` (`0=URL`, `1=PIPE_FD`, `2=SEEKABLE_FD`)
- `String streamUrl` (non-null when `transportType == URL`)
- `List<HeaderEntry> headers`
- `ParcelFileDescriptor streamFd` (non-null when `transportType == PIPE_FD || SEEKABLE_FD`)
- `boolean seekable`
- `long expiresAtEpochMs` (`0` if non-expiring)
- `AudioMetadata audio` (nullable)
- `String nowPlayingLabel` (e.g. `"Monochrome · Hi-Res Lossless · 24-bit/176.4 kHz"`)
- `boolean fallbackToLossless`
- `PluginError error` (nullable)
- `Bundle extras`
- `ParcelFileDescriptor introPrefixFd` (optional read-only, seekable URL prefix) and `long introPrefixBytes` (exact byte count beginning at byte zero, carried in extras)

The prefix contains the exact bytes served by the URL. For a seek inside the prefix, Media3 reads from that offset and opens HTTP at the first unread byte. A seek beyond the prefix opens HTTP at the requested offset. Closing the bridged source releases its prefix FD.

#### `PrefetchHint`
Batch hint for speculative match caching and intro buffering.
- `List<TrackDescriptor> tracks`
- `long epoch` (monotonic generation counter; newer epochs preempt older work)
- `boolean urgent` (`true` for next queued track or active scroll stop)
- `String sourceContext` (`"queue"`, `"visible_list"`, `"search_row"`)
- `Bundle extras` (v1.1 condition and range hints, carried separately on the wire)

#### `DownloadRequest`
- `String requestId`
- `TrackDescriptor track`
- `ParcelFileDescriptor targetFd` (writable FD opened by Spotishit)
- `String preferredQuality`
- `long resumeOffsetBytes`
- `Bundle extras`

#### `LyricsQuery`
- `TrackDescriptor track`
- `boolean preferSynced`
- `boolean allowRomanized`
- `String activeProviderId` (the plugin currently playing the track, if any)
- `Bundle extras`

#### `LyricsResult`
- `boolean found`
- `String format` (`"ttml"`, `"lrc"`, `"syllable_json"`, `"line_json"`, `"plain"`)
- `int syncType` (`0=NONE`, `100=PLAIN`, `200=LINE`, `300=SYLLABLE`)
- `String content` (for small payloads; null when `contentFd` is used)
- `ParcelFileDescriptor contentFd` (optional FD for payloads > 256 KB)
- `boolean matchedIsrc`
- `long durationMs`
- `String providerLabel`
- `PluginError error` (nullable)
- `Bundle extras`

#### `RemoteDevice`
- `String deviceId`
- `String name`
- `String deviceType` (`"Computer"`, `"Smartphone"`, `"Speaker"`, `"TV"`, etc.)
- `boolean active`
- `boolean restricted`
- `int volumePercent` (`0..100`, or `-1` if unsupported)
- `boolean supportsVolume`
- `Bundle extras`

#### `RemoteCommand`
Inbound remote playback command sent by a Connect plugin to Spotishit.
- `int commandType` (`1=PLAY`, `2=PAUSE`, `3=RESUME`, `4=SEEK`, `5=SKIP_NEXT`, `6=SKIP_PREV`, `7=TRANSFER`, `8=SET_SHUFFLE`, `9=SET_REPEAT`, `10=SET_VOLUME`, `11=ALIGN_QUEUE`)
- `String trackUri`
- `String spotifyTrackId`
- `List<String> queueTrackUris`
- `int queueIndex`
- `long positionMs`
- `String targetDeviceId`
- `boolean boolValue`
- `int intValue`
- `Bundle extras`
- `String contextUri` (nullable, carried under `CONTEXT_URI`)

The typed host methods map to `RemoteCommand` and run through `PlaybackControlDelegate`. For play and transfer, `boolValue` means start paused. For shuffle it means enabled. Repeat mode uses `intValue`. Queue alignment uses `queueTrackUris` and `queueIndex`.

#### `PlaybackSnapshot`
Current host playback state pushed to subscribed `IPlaybackObserver` plugins and returned by `IPlaybackHostControl.getCurrentSnapshot()`.
- `int state` (`0=IDLE`, `1=BUFFERING`, `2=PLAYING`, `3=PAUSED`, `4=ENDED`, `5=ERROR`)
- `TrackDescriptor track` (nullable)
- `long positionMs`
- `long durationMs`
- `float playbackSpeed`
- `String activeProviderId` (provider identifier)
- `String providerLabel`
- `boolean reportableToExternalSync`
- `boolean shuffleEnabled`
- `int repeatMode` (`0=OFF`, `1=CONTEXT`, `2=TRACK`)
- `List<String> queueUris`
- `int queueIndex`
- `long timestampElapsedMs` (`SystemClock.elapsedRealtime()`)
- `Bundle extras`
- `int pauseReason` (`0=NONE`, `1=USER`, `2=AUDIO_FOCUS_LOSS`, `3=END_OF_QUEUE`, `4=ERROR`, `5=BECAME_NOISY`)
- `String contextUri` (nullable, carried under `CONTEXT_URI`)

The player supplies the pause reason and context URI. The host publishes changes to opted-in observers.

#### `ServiceAccessToken`

Short-lived credentials returned by the broker. Fields are nullable `accessToken` and `clientToken`, `expiresAtEpochMs`, `signedOut`, optional `PluginError`, and `extras`. The broker may return null when access is unavailable.

#### `SettingItem`
Declarative settings row rendered inside Spotishit Settings. For `TEXT`, display `stringValue` in an editable field and submit edits using `updateSettingString`.
- `String key`
- `int type` (`0=GROUP`, `1=HINT`, `2=TOGGLE`, `3=CHOICE`, `4=SLIDER`, `5=ACTION`, `6=STATUS_BADGE`, `7=LAUNCH_SETTINGS`, `8=LAUNCH_AUTH`, `9=TEXT`)
- `String title`
- `String summary`
- `boolean boolValue`
- `String stringValue`
- `int intValue`
- `int minInt`
- `int maxInt`
- `int stepInt`
- `List<String> choiceValues`
- `List<String> choiceLabels`
- `int badgeLevel` (`0=NEUTRAL`, `1=OK`, `2=WARN`, `3=ERROR`)
- `boolean enabled`
- `boolean requiresDangerousMode`
- `Bundle extras`

---

### 6.2 AIDL Interfaces (Full Signatures)

#### `ISpotishitPlugin.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import android.os.Bundle;
import com.music.spotui.plugin.api.v1.IConnectPlugin;
import com.music.spotui.plugin.api.v1.IDownloadProvider;
import com.music.spotui.plugin.api.v1.IHostCallback;
import com.music.spotui.plugin.api.v1.ILyricsProvider;
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin;
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider;
import com.music.spotui.plugin.api.v1.PluginInfo;
import com.music.spotui.plugin.api.v1.PluginStatus;

interface ISpotishitPlugin {
    PluginInfo getPluginInfo(int hostApiVersion);
    PluginStatus getStatus();
    void initialize(in Bundle hostConfig, IHostCallback hostCallback);
    void shutdown();

    IMediaSourcePlugin getMediaSource();
    IDownloadProvider getDownloadProvider();
    ILyricsProvider getLyricsProvider();
    IConnectPlugin getConnectPlugin();
    IPluginSettingsProvider getSettingsProvider();

    oneway void onDeviceConditionsChanged(in Bundle deviceConditions);
    oneway void onHostAuthChanged(String serviceId, in Bundle authState);
}
```

#### `IHostCallback.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import android.os.ParcelFileDescriptor;
import com.music.spotui.plugin.api.v1.IPlaybackHostControl;
import com.music.spotui.plugin.api.v1.IPlaybackObserver;
import com.music.spotui.plugin.api.v1.PluginError;
import com.music.spotui.plugin.api.v1.PluginStatus;
import com.music.spotui.plugin.api.v1.ServiceAccessToken;
import com.music.spotui.plugin.api.v1.TrackDescriptor;

interface IHostCallback {
    int getHostApiVersion();
    oneway void notifyStatusChanged(in PluginStatus status);
    oneway void notifySettingsChanged();
    oneway void reportError(in PluginError error);
    oneway void requestToast(String message);

    void registerPlaybackObserver(IPlaybackObserver observer);
    void unregisterPlaybackObserver(IPlaybackObserver observer);
    IPlaybackHostControl getPlaybackControl();

    ServiceAccessToken requestServiceAccessToken(String serviceId, boolean forceRefresh);
    oneway void notifyDefaultPriorityChanged(int defaultPriority);
    oneway void notifyTrackOverrideChanged(in TrackDescriptor track);
    ParcelFileDescriptor openMediaCacheWriteFd(String cacheKey, String qualityTier, long expectedBytes);
}
```

#### `IMediaSourcePlugin.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import android.os.Bundle;
import com.music.spotui.plugin.api.v1.MatchResult;
import com.music.spotui.plugin.api.v1.PrefetchHint;
import com.music.spotui.plugin.api.v1.StreamResult;
import com.music.spotui.plugin.api.v1.TrackDescriptor;

interface IMediaSourcePlugin {
    MatchResult matchTrack(in TrackDescriptor track);
    StreamResult resolveStream(in TrackDescriptor track, in MatchResult previousMatch);
    oneway void prefetchHints(in PrefetchHint hint);
    oneway void cancelPrefetch(long epoch);
    oneway void notifyNowPlayingSelected(String spotishitTrackId, boolean active);
    oneway void prefetchWithConditions(in PrefetchHint hint, in Bundle conditions);
}
```

#### `IDownloadProvider.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.DownloadRequest;
import com.music.spotui.plugin.api.v1.IDownloadCallback;
import com.music.spotui.plugin.api.v1.TrackDescriptor;

interface IDownloadProvider {
    boolean canDownload(in TrackDescriptor track);
    void startDownload(in DownloadRequest request, IDownloadCallback callback);
    oneway void cancelDownload(String requestId);
}
```

#### `IDownloadCallback.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.AudioMetadata;
import com.music.spotui.plugin.api.v1.PluginError;

interface IDownloadCallback {
    oneway void onProgress(String requestId, long bytesWritten, long totalBytes);
    oneway void onCompleted(String requestId, in AudioMetadata metadata);
    oneway void onFailed(String requestId, in PluginError error);
}
```

#### `ILyricsProvider.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.LyricsQuery;
import com.music.spotui.plugin.api.v1.LyricsResult;

interface ILyricsProvider {
    LyricsResult fetchLyrics(in LyricsQuery query);
}
```

#### `IConnectPlugin.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.PlaybackSnapshot;
import com.music.spotui.plugin.api.v1.PluginError;
import com.music.spotui.plugin.api.v1.RemoteDevice;

interface IConnectPlugin {
    List<RemoteDevice> getRemoteDevices();
    RemoteDevice getActiveRemoteDevice();
    PluginError transferToRemote(String deviceId, String spotifyTrackId, long positionMs);
    PluginError pauseRemote(String deviceId);
    long queryRemoteTrackPosition(String spotifyTrackId);
    oneway void notifyLocalTrackPlayback(in PlaybackSnapshot snapshot);
}
```

#### `IPlaybackObserver.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.PlaybackSnapshot;

interface IPlaybackObserver {
    oneway void onPlaybackStateChanged(in PlaybackSnapshot snapshot);
    oneway void onPositionDiscontinuity(long newPositionMs, long durationMs);
    oneway void onQueueChanged(in List<String> queueUris, int currentIndex);
    oneway void onAudioRenderingChanged(boolean isRenderingLocally, String providerId);
}
```

#### `IPlaybackHostControl.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.PlaybackSnapshot;
import com.music.spotui.plugin.api.v1.PluginError;
import com.music.spotui.plugin.api.v1.RemoteCommand;

interface IPlaybackHostControl {
    PluginError executeRemoteCommand(in RemoteCommand command);
    PlaybackSnapshot getCurrentSnapshot();

    PluginError playWithContext(String contextUri, String trackUri, int trackIndex, long positionMs, boolean startPaused);
    PluginError transferPlayback(String targetDeviceId, String trackUri, long positionMs, boolean startPaused);
    PluginError setShuffle(boolean enabled);
    PluginError setRepeatMode(int repeatMode);
    PluginError alignQueue(in List<String> queueTrackUris, int currentIndex);
}
```

#### `IPluginSettingsProvider.aidl`
```aidl
package com.music.spotui.plugin.api.v1;

import com.music.spotui.plugin.api.v1.PluginError;
import com.music.spotui.plugin.api.v1.SettingItem;

interface IPluginSettingsProvider {
    List<SettingItem> getSettingsSchema();
    PluginError updateSettingBool(String key, boolean value);
    PluginError updateSettingString(String key, String value);
    PluginError updateSettingInt(String key, int value);
    PluginError invokeSettingAction(String key);
}
```

---

### 6.3 Host configuration and prefetch

`initialize` receives the following `PluginContract.ExtraKeys`. The host pushes condition keys on changes to a bound v1.1 plugin and includes them on v1.1 prefetch requests. Plugins should suspend speculative work if the host supplies no preload permission.

| Key | Type | Meaning |
| --- | --- | --- |
| `HOST_LOCALE_TAG` | String | BCP 47 language tag |
| `HOST_APP_VERSION` | String | App-supplied version |
| `HOST_ALLOWED_NETWORK_TYPE` | Int | Active network classification from `NetworkType` |
| `HOST_PRELOAD_ENABLED` | Boolean | App permits preload |
| `HOST_IS_METERED` | Boolean | Active network is metered |
| `HOST_DATA_SAVER_ACTIVE` | Boolean | Android Data Saver is active |
| `HOST_BATTERY_SAVER_ACTIVE` | Boolean | Android Battery Saver is active |
| `HOST_SCREEN_INTERACTIVE` | Boolean | False while the screen is off |
| `HOST_ALLOW_METERED_PREFETCH` | Boolean | User permits metered-network prefetch |
| `HOST_ALLOW_BATTERY_SAVER_PREFETCH` | Boolean | User permits Battery Saver prefetch |

With a `MediaCacheWarmer` installed, the host offers `PREFETCH_RANGE_BYTES` (512 KiB) for an optional byte-zero warm-up. A prefetch-capable plugin can request a write FD with `openMediaCacheWriteFd`, up to 4 MiB, and publish the same provider-local key under `MEDIA_CACHE_KEY` in the URL stream result. The app's cache integration scopes keys to the approved plugin, validates writes, and commits only a complete prefix. The bridge exposes the key alongside the Media3 source.

### 6.4 Picker and stream refresh

The picker capability uses `PICKER_ACTION` in the approved package. `PluginHost.createPickerIntent` sets `EXTRA_PICKER_TRACK` and `EXTRA_PICKER_PLUGIN_ID`. Optional `EXTRA_PICKER_MISSING` and `EXTRA_PICKER_QUERY` control the initial picker display. On save or clear, return `RESULT_OK` with the plugin ID and `EXTRA_PICKER_OVERRIDE_CHANGED=true`. YouTube also returns the affected store key in `EXTRA_PICKER_OVERRIDE_KEY`. The host correlates the result with the original launch and calls `onTrackOverrideChanged` for that track. An approved picker can also notify the host of an override change over Binder. The app invalidates cached streams and reloads the track if it is current.

For expired or rejected URLs, call `PluginDispatcher.refreshPlayback(track, providerId)`. The dispatcher re-resolves the same provider with `spotishit.stream.force_refresh` (`FORCE_STREAM_REFRESH`, boolean true) in `TrackDescriptor.extras`. Plugins with signed or cached URLs should use this flag to obtain a fresh URL.

## 7. Threading, Timeouts, and Resource Ownership

### 7.1 Binder Threading Rules

- **Host rule:** Spotishit never invokes synchronous AIDL methods from the Android main/UI thread. All plugin queries run on bounded host coroutine dispatchers / worker pools.
- **Plugin rule:** Binder calls arrive on an arbitrary Android Binder thread pool thread. Plugins must not mutate UI state directly from Binder callbacks and should offload network or blocking I/O to their own executors/coroutines for `oneway` methods (`prefetchHints`, callbacks) while returning promptly on synchronous calls.
- **`oneway` backpressure:** High-frequency state updates (`notifyLocalTrackPlayback`, `onPlaybackStateChanged`, `onProgress`, `prefetchHints`) are `oneway` so neither side stalls on the other's event loop.

### 7.2 Operation Timeout Budgets

Spotishit enforces per-operation timeouts using cancellation tokens (`Job` / request epoch) so a slow or hung plugin never blocks playback dispatch:

| Operation | Default Host Timeout | Behavior on Timeout |
| --- | --- | --- |
| `getPluginInfo` / `initialize` | 2,000 ms | Mark plugin degraded; re-bind on next explicit retry or request. |
| `matchTrack` (background/unpinned) | 3,000 ms | Treat as uncached miss for current request; fall through to next provider. |
| `matchTrack` (tapped / pinned) | 1,500 ms (unpinned fallback) / 6,000 ms (pinned) | Unpinned falls through; pinned stops playback and surfaces error message. |
| `resolveStream` | 5,000 ms | Treat as failed provider attempt; advance fallback chain unless pinned. |
| `prefetchHints` | `oneway` (non-blocking) | Host debounces offers and advances `epoch` so stale work is dropped. |
| `startDownload` | 5,000 ms IPC handshake; 180 s transfer watchdog | Watchdog resets on `onProgress`; cancels via `cancelDownload` on stall. |
| `fetchLyrics` | 4,000 ms | Falls back to next lyrics provider. |
| `getRemoteDevices` / `transferToRemote` | 5,000 ms | Displays retry affordance in Connect sheet. |
| `getSettingsSchema` / updates | 1,500 ms | Shows non-blocking inline error banner in Settings. |

### 7.3 `ParcelFileDescriptor` Lifecycle

1. **Stream Pipes (`TRANSPORT_PIPE_FD`):**
   - When returning a pipe created with `ParcelFileDescriptor.createReliablePipe()` or `createPipe()`, the plugin duplicates/returns the **read end** in `StreamResult.streamFd`, closes its local copy of the read end immediately after marshaling, and streams bytes into the **write end** on a background thread.
   - The plugin closes the write end cleanly on EOF, or calls `closeWithError(reason)` on failure.
   - Spotishit wraps the read end inside an ExoPlayer `DataSource` and closes it when playback stops, skips, or seeks past end.
2. **Seekable File Descriptors (`TRANSPORT_SEEKABLE_FD`):**
   - For pre-buffered or chunk-cached files inside the plugin's own private storage, the plugin opens a read-only FD (`ParcelFileDescriptor.MODE_READ_ONLY`) and passes it in `StreamResult.streamFd` with `seekable = true`.
3. **Downloads (`DownloadRequest.targetFd`):**
   - Spotishit creates a temporary file in its private staging directory, passes an open read-write FD to the plugin, and closes its local write copy only after verifying completion via `IDownloadCallback.onCompleted` before atomically committing the file into `DownloadCache`.
   - On `onFailed` or cancellation, Spotishit closes the FD and deletes the staging file.
4. **Transaction Size Limit:** Android Binder imposes a ~1 MB per-process transaction buffer limit. Large payloads (audio bytes, large TTML/JSON lyrics > 256 KB) must cross via `ParcelFileDescriptor` (`streamFd`, `targetFd`, `contentFd`) or HTTP URL rather than inline `byte[]` or `String` values.

---

## 8. Error Model

All recoverable failures return a structured `PluginError` rather than throwing unchecked exceptions across Binder (`DeadObjectException` / `RemoteException` are caught by the host to detect process death and trigger controlled re-binding or fallback).

| Error Code Constant | Value | Meaning & Host Handling |
| --- | --- | --- |
| `ERROR_NONE` | `0` | Success. |
| `ERROR_UNKNOWN` | `1` | Unspecified plugin failure; log and advance fallback chain. |
| `ERROR_NETWORK` | `2` | Connectivity or upstream HTTP failure; retryable unless offline. |
| `ERROR_NOT_FOUND` | `3` | Track or lyrics do not exist in this provider (`"<Plugin> doesn't have this track"` when pinned). |
| `ERROR_AUTH_REQUIRED` | `4` | Missing or expired credentials; host surfaces sign-in prompt if `CAP_AUTH_ACTIVITY` is set. |
| `ERROR_RATE_LIMITED` | `5` | Upstream quota/rate limit; honor `retryAfterMs` cooldown before re-querying. Without `retryAfterMs` the host waits 30 s, doubling for each repeated report up to 30 minutes. Background requests to an extension are spaced (2.5 s, 10 s within an hour of a report), and a tap on a song pinned to the extension asks again for up to 12 s; see the [extension debugging guide](../extension-debugging.md). |
| `ERROR_ACCOUNT_SUSPENDED` | `6` | Provider account rejected/suspended; auto-disable provider and notify user once. |
| `ERROR_QUALITY_UNAVAILABLE` | `7` | Requested tier (e.g., Dolby Atmos) unavailable; allow host Atmos → Lossless fallback. |
| `ERROR_INVALID_ARGUMENT` | `8` | Malformed `TrackDescriptor` or invalid setting key/value. |
| `ERROR_UNSUPPORTED` | `9` | Requested operation or command not supported by plugin. |
| `ERROR_CANCELLED` | `10` | Operation aborted by host (`cancelDownload`, `cancelPrefetch`). |
| `ERROR_HOST_REJECTED` | `11` | Host caller check failed or plugin approval revoked. |

### Pinned Track Semantics

Spotishit supports per-track pinning (`Tune.pin` equivalent). When `TrackDescriptor.pinned == true`:
- Spotishit suppresses network/quality auto-skip heuristics for that plugin.
- If the pinned plugin returns `ERROR_NOT_FOUND` or fails stream resolution, Spotishit **does not fall back** to another provider; it pauses playback and shows `PluginError.userMessage` (or `"<PluginName> doesn't have this track"`).

---

## 9. Sandboxed vs. Dangerous Mode

### 9.1 Comparison

| Aspect | Sandboxed Mode (Default) | Dangerous Mode (Opt-In) |
| --- | --- | --- |
| Execution boundary | Separate APK process & Linux UID | Loaded in-process via `PathClassLoader` / `createPackageContext(..., CONTEXT_INCLUDE_CODE)` |
| Memory & storage isolation | Complete OS isolation | Shares Spotishit process memory, storage access, and lifecycle |
| Exposed host API | AIDL interfaces (`ISpotishitPlugin`, `IHostCallback`, `IPlaybackHostControl`) | AIDL metadata + `SpotishitDangerousHost` Java/Kotlin interfaces |
| Default state after install | Pending approval (disabled until approved) | Pending approval; Dangerous Mode remains **OFF** even after normal approval |
| Signing key rotation | Re-approval required | Dangerous Mode immediately disabled + re-consent required |
| Target use cases | Streaming providers, downloaders, lyrics, Spotify Connect | Embedded browser playback engines requiring synchronized audio focus & Web API DOM hooks (Firefox/GeckoView) |

### 9.2 Exact Host APIs Exposed

#### Sandboxed Host API (via Binder)
- `IHostCallback`:
  - `getHostApiVersion()`
  - `notifyStatusChanged(PluginStatus)`
  - `notifySettingsChanged()`
  - `reportError(PluginError)`
  - `requestToast(String)`
  - `registerPlaybackObserver(IPlaybackObserver)` / `unregisterPlaybackObserver(IPlaybackObserver)`
  - `getPlaybackControl()` → `IPlaybackHostControl` (only if `CAP_REMOTE_CONTROL` approved)
- `IPlaybackHostControl`:
  - `executeRemoteCommand(RemoteCommand)`
  - `getCurrentSnapshot()`
  - `playWithContext`, `transferPlayback`, `setShuffle`, `setRepeatMode`, and `alignQueue`

The sandboxed callback also exposes `notifyDefaultPriorityChanged`, `notifyTrackOverrideChanged`, `openMediaCacheWriteFd`, and `requestServiceAccessToken(serviceId, forceRefresh)`. Token requests require an active approved Connect session and the caller UID associated with the plugin. The app-provided `ServiceAccessTokenBroker` checks the service, signing pin and service-specific user grant. The app calls `notifyHostAuthenticationChanged` on refresh, expiry, and sign-out. The host sends only `AUTH_EXPIRES_AT_MS` and `AUTH_SIGNED_OUT` in the notification.

#### Dangerous-Mode Host API (`com.music.spotui.plugin.api.dangerous`)
Loaded plugins receive a `SpotishitDangerousHost` instance passed into `DangerousPluginEntry.onAttachHost(host)`:
1. **`SpotishitDangerousHost`:**
   - `getHostApiVersion(): Int`
   - `getApplicationContext(): Context`
   - `getActiveLocaleTag(): String` (host UI/content locale tag for embedded web runtimes)
   - `getEngineTransportHost(): EngineTransportHost`
   - `getWebPlaybackCoordinator(): WebPlaybackCoordinator`
   - `getHostUiEnvironment(): HostUiEnvironment`
   - `getPlaybackControl(): IPlaybackHostControl`
2. **`EngineTransportHost`** (replaces direct coupling to `EngineBrowserState` / `ExoPlayer` focus handoff):
   - `requestWebTransportOwnership(pluginId: String): Boolean`
   - `releaseWebTransportOwnership(pluginId: String, handoffToNative: Boolean)`
   - `isWebTransportOwner(pluginId: String): Boolean`
   - `notifyNativeSelectionHandoff(pluginId: String)`
   - `notifyMediaCryptoReady(sessionId: String)` / `notifyMediaCryptoReleased(sessionId: String)` (for optional CDM coordination)
3. **`WebPlaybackCoordinator`** (replaces direct coupling to `SongPlayer` + `PlaybackSyncTrack` + `SpotifyWebPlayer` callbacks):
   - `registerWebPlaybackEngine(pluginId: String, engine: DangerousWebPlaybackEngine)`
   - `unregisterWebPlaybackEngine(pluginId: String)`
   - `reportWebPlaybackState(snapshot: PlaybackSnapshot)`
   - `reportWebPlaybackUnavailable(spotishitTrackId: String, reason: String)`
   - `lookupTrackIdForUri(spotishitTrackId: String): String?`
4. **`HostUiEnvironment`:**
   - `getForegroundActivity(): Activity?`
   - `attachBackgroundHostView(view: View)` / `detachBackgroundHostView(view: View)` (for off-screen browser surfaces such as `GeckoView` while avoiding raw `WindowManager` overlays)
   - `requestToast(message: String)`


---

## 10. User Consent Flow

### 10.1 Standard Sandboxed Plugin Approval

1. User opens **Settings → Plugins** (or responds to a newly-installed plugin notification).
2. Unapproved plugins appear under **Available plugins (Approval required)** displaying:
   - App icon, `displayName`, `packageName`, `versionName`
   - Certificate SHA-256 fingerprint (short + expandable full hex)
   - List of declared capabilities in plain language (e.g., *Resolve audio streams*, *Download tracks*, *Read playback state*)
3. Tapping **Approve & Enable** stores `(packageName, certSha256, approvedCapabilities)` and enables binding.

### 10.2 Dangerous Mode Consent Flow

A plugin requesting in-process execution **never** loads in-process automatically, even if approved as a sandboxed plugin:

1. **Settings → Plugins → \<Plugin Name\>** displays a **Restricted / In-Process Execution** card with a switch defaulted to **OFF**.
2. Toggling the switch ON opens a full-screen consent dialog (`DangerousModeConsentActivity`) containing:
   - Plugin name, package ID, version, and signing certificate SHA-256
   - Author-supplied `DANGEROUS_REASON`
   - Explicit risk disclosures:
     - Runs directly inside Spotishit's process and memory space
     - Can read active account state, queues, playback history, and host storage
     - Bugs or crashes in the plugin can crash Spotishit
     - Automatically disabled if the plugin's signing certificate changes
3. Confirmation requires an explicit affirmative action (**Enable in-process access**, optionally protected by a brief delay or confirmation checkbox).
4. Spotishit records the granted certificate pin `(packageName, certSha256, dangerousApproved = true)` and prompts a clean initialization/restart if required by the native web engine.
