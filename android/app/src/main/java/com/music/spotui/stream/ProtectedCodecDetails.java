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

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.PersistableBundle;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;

final class ProtectedCodecDetails {
    private ProtectedCodecDetails() {
    }

    static String format(MediaFormat mediaFormat) {
        if (mediaFormat == null) {
            return "unavailable";
        }
        StringBuilder sb = new StringBuilder();
        try {
            if (mediaFormat.containsKey("mime")) {
                sb.append("mime=");
                sb.append(safe(mediaFormat.getString("mime")));
            }
            String[] strArr = {"sample-rate", "channel-count", "aac-profile", "pcm-encoding", "is-adts", "channel-mask", "encoder-delay", "encoder-padding", "max-input-size"};
            for (int i = 0; i < 9; i++) {
                String str = strArr[i];
                if (mediaFormat.containsKey(str)) {
                    sb.append(' ');
                    sb.append(str);
                    sb.append('=');
                    sb.append(mediaFormat.getInteger(str));
                }
            }
            if (mediaFormat.containsKey("csd-0")) {
                ByteBuffer byteBuffer = mediaFormat.getByteBuffer("csd-0");
                sb.append(" csd0Bytes=");
                sb.append(byteBuffer == null ? -1 : byteBuffer.remaining());
            }
        } catch (Throwable unused) {
            sb.append(" formatFieldsUnavailable=true");
        }
        return sb.toString();
    }

    static String metrics(PersistableBundle persistableBundle) {
        if (persistableBundle == null) {
            return "unavailable";
        }
        StringBuilder sb = new StringBuilder();
        try {
            ArrayList<String> arrayList = new ArrayList(persistableBundle.keySet());
            Collections.sort(arrayList);
            int i = 0;
            for (String str : arrayList) {
                if (str.matches("android\\.media\\.mediacodec\\.[A-Za-z0-9._-]{1,80}")) {
                    Object obj = persistableBundle.get(str);
                    if ((obj instanceof Number) || (obj instanceof Boolean)) {
                        sb.append(str.substring(25));
                        sb.append('=');
                        sb.append(obj);
                        sb.append(' ');
                    } else if (str.equals("android.media.mediacodec.codec") || str.equals("android.media.mediacodec.mime") || str.equals("android.media.mediacodec.mode")) {
                        sb.append(str.substring(25));
                        sb.append('=');
                        sb.append(safe(String.valueOf(obj)));
                        sb.append(' ');
                    }
                    i++;
                    if (i >= 32) {
                        break;
                    }
                }
            }
        } catch (Throwable unused) {
            sb.append("metricsUnavailable=true");
        }
        return sb.length() == 0 ? "no-supported-fields" : sb.toString();
    }

    static String safe(String str) {
        return (str == null || !str.matches("[A-Za-z0-9._/+ :-]{1,96}")) ? "unavailable" : str;
    }

    static String error(Throwable th) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (th != null && i < 8) {
            try {
                if (th instanceof MediaCodec.CryptoException) {
                    sb.append(" cryptoErrorCode=");
                    sb.append(((MediaCodec.CryptoException) th).getErrorCode());
                }
                if (th instanceof MediaCodec.CodecException) {
                    MediaCodec.CodecException codecException = (MediaCodec.CodecException) th;
                    sb.append(" codecDiagnostic=");
                    sb.append(safe(codecException.getDiagnosticInfo()));
                    sb.append(" transient=");
                    sb.append(codecException.isTransient());
                    sb.append(" recoverable=");
                    sb.append(codecException.isRecoverable());
                }
                i++;
                th = th.getCause();
            } catch (Throwable unused) {
                sb.append(" codecErrorDetailsUnavailable=true");
            }
        }
        return sb.toString();
    }
}
