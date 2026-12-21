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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProtectedAssetLoader {
    private final Consumer<String> reporter;
    private final Consumer<String> stages;

    ProtectedAssetLoader(Consumer<String> consumer, Consumer<String> consumer2) {
        this.reporter = consumer;
        this.stages = consumer2;
    }

    void trace(String str) {
        this.reporter.accept(str);
    }

    void step(String str) {
        Throwable th = null;
        this.stages.accept(str);
    }

    /**
     * Resolves the encrypted asset for one track: exact metadata first, then the MP4 manifest, then
     * the installed production resolver, and finally the CDN address.
     *
     * @param trackId          Spotify track id
     * @param expectedDuration duration from the queue row, used to reject a different recording
     * @param bearer           web player bearer token
     * @param stillWanted      false once the request was superseded
     */
    ProtectedPreparation.Result load(
            String trackId,
            long expectedDuration,
            final String bearer,
            BooleanSupplier stillWanted) throws Exception {
        FutureTask<String> manifestTask = new FutureTask<>(
                () -> Drmare.manifest(trackId, "file_ids_mp4", bearer));
        Thread thread = new Thread(manifestTask, "SpotifyProtectedManifest");
        thread.setDaemon(true);
        thread.start();
        try {
            String gid = Drmare.gid(trackId);
            step("metadata-request");
            String response = Drmare.metadata(gid, bearer);
            trace("metadata response received; chars=" + response.length());
            step("metadata-parse");
            JSONObject metadata = new JSONObject(response);
            String responseGid = metadata.optString("gid");
            boolean gidMatches = ProtectedPolicy.gid(responseGid, gid);
            String gidShape;
            if (responseGid.matches("[0-9a-fA-F]{32}")) {
                gidShape = "hex32";
            } else if (responseGid.matches("[A-Za-z0-9+/]{22}==")) {
                gidShape = "base64-16-bytes";
            } else {
                gidShape = "other-length-" + responseGid.length();
            }
            trace("metadata summary; gidPresent=" + metadata.has("gid") + " gidShape=" + gidShape
                    + " gidMatches=" + gidMatches + " durationPresent=" + metadata.has("duration")
                    + " fileArray=" + (metadata.optJSONArray("file") != null)
                    + " alternativeArray=" + (metadata.optJSONArray("alternative") != null));
            step("metadata-identity");
            if (!gidMatches) {
                throw new IllegalStateException("exact metadata identity unavailable");
            }
            long durationMs = metadata.optLong("duration");
            step("metadata-duration");
            trace("metadataDurationMs=" + durationMs + " expectedDurationMs=" + expectedDuration);
            if (!ProtectedPolicy.duration(durationMs, expectedDuration)) {
                throw new IllegalStateException("metadata duration mismatch");
            }
            JSONArray files = metadata.optJSONArray("file");
            step("metadata-assets");
            ArrayList<String> assets = new ArrayList<>();
            int bestBitrate = Integer.MAX_VALUE;
            if (files != null) {
                // Every entry is considered; only the first MAX_ASSETS are traced.
                for (int i = 0; i < files.length(); i++) {
                    JSONObject file = files.optJSONObject(i);
                    if (file == null) {
                        continue;
                    }
                    String fileId = file.optString("file_id");
                    String format = file.optString("format");
                    if (i < MAX_ASSETS) {
                        trace("asset index=" + i
                                + " format=" + (format.matches("[A-Z0-9_]{1,48}") ? format : "unknown")
                                + " validFileId=" + fileId.matches(FILE_ID_PATTERN)
                                + " supported=" + ProtectedPolicy.asset(fileId, format));
                    }
                    if (ProtectedPolicy.asset(fileId, format)) {
                        int bitrate = Drmare.formatBitrate(format);
                        if (bitrate <= 0 || bitrate >= bestBitrate) {
                            assets.add(fileId);
                        } else {
                            assets.add(0, fileId);
                            bestBitrate = bitrate;
                        }
                    }
                }
            }
            trace("rootFileCount=" + (files == null ? 0 : files.length())
                    + " eligibleAssetCount=" + assets.size());
            ProtectedAlternatives.protectedAssets(assets, trackId, bearer, expectedDuration);
            if (assets.isEmpty()) {
                if (!stillWanted.getAsBoolean()) {
                    trace("manifest resolution stopped: request superseded or fallback deferred");
                    throw new InterruptedException("preparation superseded");
                }
                step("audio-manifest-request");
                trace("metadata matched but supplied no supported audio; requesting file_ids_mp4 for the same track");
                String manifest = manifestTask.get();
                trace("MP4 manifest response received; chars=" + manifest.length());
                step("audio-manifest-parse");
                JSONObject manifestJson = new JSONObject(manifest);
                JSONArray inventory = ProtectedAssets.mp4Inventory(manifestJson);
                trace("manifest summary; mp4Array=" + (manifestJson.optJSONArray("file_ids_mp4") != null)
                        + " mp4Object=" + (manifestJson.optJSONObject("file_ids_mp4") != null)
                        + " rootEntryCount=" + (inventory == null ? 0 : inventory.length())
                        + " returnedTrackUri=" + (manifestJson.has("uri") || manifestJson.has("track_uri"))
                        + " returnedDuration=" + (manifestJson.has("duration") || manifestJson.has("duration_ms")));
                if (inventory != null) {
                    for (int i = 0; i < Math.min(inventory.length(), MAX_ASSETS); i++) {
                        JSONObject entry = inventory.optJSONObject(i);
                        if (entry != null) {
                            trace("manifest asset index=" + i
                                    + " format=" + ProtectedAssets.formatLabel(entry.optString("format"))
                                    + " validFileId=" + entry.optString("file_id").matches(FILE_ID_PATTERN));
                        }
                    }
                }
                step("audio-manifest-assets");
                java.util.List<ProtectedAssets.Asset> parsed = ProtectedAssets.manifest(
                        manifestJson, trackId, gid, expectedDuration);
                for (ProtectedAssets.Asset asset : parsed) {
                    assets.add(asset.id);
                }
                trace("eligibleManifestAssetCount=" + assets.size());
                if (assets.isEmpty()) {
                    trace("unrecognized manifest schema (names/types only)\n"
                            + ProtectedSchema.describe(manifestJson));
                    if (!stillWanted.getAsBoolean()) {
                        throw new InterruptedException("preparation superseded");
                    }
                    step("production-manifest-resolver");
                    trace("typed manifest parser has no assets; checking the installed production resolver for the same track");
                    for (String candidate : (String[]) NbStream.legacy("candidateFileIds",
                            new Class[]{String.class, String.class, String.class, String.class},
                            new Object[]{trackId, bearer, "", APP_VERSION})) {
                        if (candidate != null && candidate.matches(FILE_ID_PATTERN)
                                && !assets.contains(candidate)) {
                            assets.add(candidate);
                        }
                        if (assets.size() >= 3) {
                            break;
                        }
                    }
                    trace("productionResolvedAssetCount=" + assets.size());
                    if (assets.isEmpty()) {
                        throw new IllegalStateException("no protected MP4 manifest asset");
                    }
                } else {
                    trace("selectedManifestFormat="
                            + ProtectedAssets.formatLabel(parsed.get(0).format));
                }
            }
            if (!stillWanted.getAsBoolean()) {
                trace("asset resolution stopped: request superseded");
                throw new InterruptedException("preparation superseded");
            }
            step("cdn-resolve");
            String assetId = assets.get(0);
            String cdn = (String) NbStream.legacy("resolveCdn",
                    new Class[]{String.class, String.class, String.class, String.class},
                    new Object[]{assetId, bearer, "", APP_VERSION});
            if (cdn == null || !cdn.startsWith("https://")) {
                throw new IllegalStateException("encrypted CDN unavailable");
            }
            trace("encrypted CDN resolved; https=true");
            manifestTask.cancel(true);
            return new ProtectedPreparation.Result(assetId, cdn);
        } catch (Throwable error) {
            manifestTask.cancel(true);
            throw error;
        }
    }

    private static final int MAX_ASSETS = 12;
    private static final String FILE_ID_PATTERN = "[0-9a-fA-F]{40}";
    private static final String APP_VERSION = "1.2.59.502.gc8679f9c";
}
