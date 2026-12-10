/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.stream;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import java.util.function.Consumer;

final class StandbyDirect {
    static /* synthetic */ void lambda$prepare$0(String str) {
    }

    static /* synthetic */ void lambda$prepare$1(String str) {
    }

    static /* synthetic */ DrmSessionManager lambda$prepare$2(DefaultDrmSessionManager defaultDrmSessionManager, MediaItem mediaItem) {
        return defaultDrmSessionManager;
    }

    private StandbyDirect() {
    }

    static Object metadata(Object obj, Object obj2) throws Exception {
        MediaMetadata.Builder albumTitle = new MediaMetadata.Builder().setTitle(DownloadReuse.text(obj2, "getTitle")).setArtist(DownloadReuse.text(obj2, "getSinger")).setAlbumTitle(DownloadReuse.text(obj2, "getAlbum"));
        String strText = DownloadReuse.text(obj2, "getCoverUri");
        if (!strText.isEmpty()) {
            albumTitle.setArtworkUri(Uri.parse(strText));
        }
        return ((MediaItem) obj).buildUpon().setMediaMetadata(albumTitle.build()).build();
    }

    static void prepare(Context context, Object obj, Object obj2, Object obj3, String str) throws Exception {
        prepare(context, obj, obj2, obj3, str, null, null);
    }

    /**
     * Prepares a muted Direct standby player. When [song] and [query] are given, the full
     * playback-cache copy of the track is written as soon as the standby licence is installed
     * ({@link DirectEagerCache}), with the keys of that licence.
     */
    static void prepare(Context context, Object obj, Object obj2, Object obj3, String str,
                        Object song, String query) throws Exception {
        ProtectedWebAuth.State stateCurrent = ProtectedWebAuth.current(str);
        if (stateCurrent == null) {
            throw new IllegalStateException("Spotify playback authentication is not ready");
        }
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory().setUserAgent("Spotishit Media3").setConnectTimeoutMs(8000).setReadTimeoutMs(8000);
        HttpMediaDrmCallback httpMediaDrmCallback = new HttpMediaDrmCallback("https://spclient.wg.spotify.com/widevine-license/v1/audio/license", true, httpFactory);
        httpMediaDrmCallback.setKeyRequestProperty("Authorization", "Bearer " + stateCurrent.bearer);
        httpMediaDrmCallback.setKeyRequestProperty("client-token", stateCurrent.clientToken);
        httpMediaDrmCallback.setKeyRequestProperty("Content-Type", "application/octet-stream");
        final ProtectedCryptoAudit audit = song == null ? null : new ProtectedCryptoAudit(new Consumer<String>() {
            @Override
            public void accept(String message) {
            }
        });
        final DefaultDrmSessionManager defaultDrmSessionManagerBuild = ProtectedDrmConfig.builder(new Consumer() {
            @Override
            public final void accept(Object obj4) {
                StandbyDirect.lambda$prepare$0((String) obj4);
            }
        }, audit).build(httpMediaDrmCallback);
        MediaItem mediaItemBuild = ((MediaItem) obj2).buildUpon().setCustomCacheKey("spotishit-protected:" + String.valueOf(PlaybackReflect.field(obj3, "assetId"))).setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setLicenseUri("https://spclient.wg.spotify.com/widevine-license/v1/audio/license").setForceDefaultLicenseUri(true).setPlayClearContentWithoutKey(false).build()).build();
        DataSource.Factory upstream = httpFactory;
        if (Boolean.TRUE.equals(PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "isSpotifyPlaybackCacheEnabled", new Object[]{context}))) {
            upstream = ((CacheDataSource.Factory) PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SongPlayer"), "cacheDataSourceFactory", new Object[]{context})).setUpstreamDataSourceFactory(httpFactory);
        }
        MediaSource source = new DefaultMediaSourceFactory(upstream, new ProtectedSamples(new Consumer() {
            @Override
            public final void accept(Object obj4) {
                StandbyDirect.lambda$prepare$1((String) obj4);
            }
        }).factory()).setDrmSessionManagerProvider(new DrmSessionManagerProvider() {
            public final DrmSessionManager get(MediaItem mediaItem) {
                return StandbyDirect.lambda$prepare$2(defaultDrmSessionManagerBuild, mediaItem);
            }
        }).createMediaSource(mediaItemBuild);
        if (audit != null) {
            final ExoPlayer player = (ExoPlayer) obj;
            final String assetId = String.valueOf(PlaybackReflect.field(obj3, "assetId"));
            final String trackId = DownloadReuse.text(song, "getSpotifyTrackId");
            final MediaItem.LocalConfiguration local = mediaItemBuild.localConfiguration;
            final String cdn = local == null ? "" : String.valueOf(local.uri);
            final Context app = context.getApplicationContext();
            source.addDrmEventListener(new android.os.Handler(android.os.Looper.getMainLooper()), new DrmSessionEventListener() {
                @Override
                public void onDrmKeysLoaded(int windowIndex, MediaSource.MediaPeriodId mediaPeriodId) {
                    DirectEagerCache.start(app, song, query, trackId, assetId, cdn, audit.licensedSession(), player);
                }
            });
        }
        ((ExoPlayer) obj).setMediaSource(source);
    }
}
