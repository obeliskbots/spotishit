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

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/**
 * Content provider that answers playback-account requests from the setup screens.
 *
 * <p>Only the application itself may call it; the calling uid is checked before
 * {@link PlaybackAccounts#command} handles the request. The authority is
 * {@code com.music.spotishit.playbackaccounts}.
 */
public final class PlaybackAccountProvider extends ContentProvider {
    public boolean onCreate() { PlaybackAccounts.install(getContext()); return true; }
    public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != Process.myUid()) { throw new SecurityException("Private playback account session"); }
        return PlaybackAccounts.command(getContext(), method, extras == null ? new Bundle() : extras);
    }
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    public String getType(Uri uri) { return null; }
    public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
