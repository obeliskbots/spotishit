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
import androidx.media3.decoder.CryptoInfo;
import androidx.media3.exoplayer.drm.ExoMediaDrm;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class ProtectedCryptoAudit {
    private boolean closed;
    private byte[] cryptoSession;
    private long frameworkMismatches;
    private long idMismatches;
    private long malformed;
    private boolean metadataReported;
    private byte[] queuedId;
    private long queues;
    private final Consumer<String> reporter;
    private byte[] responseSession;
    private long sizeMismatches;
    private final List<Session> sessions = new ArrayList();
    private final List<byte[]> containerIds = new ArrayList();
    private int mode = -1;
    private int subsamples = -1;
    private int ivBytes = -1;
    private int encryptedBlocks = -1;
    private int clearBlocks = -1;
    private long clearBytes = -1;
    private long encryptedBytes = -1;
    private long queuedBytes = -1;
    private String containerMatch = "unknown";
    private String licensedMatch = "unknown";
    private String sizesMatch = "unknown";
    private String frameworkMatch = "unknown";
    private String securityLevel = "unknown";

    ProtectedCryptoAudit(Consumer<String> consumer) {
        this.reporter = consumer;
    }

    synchronized void cryptoSession(byte[] bArr, String str) {
        if (!this.closed && bArr != null) {
            this.cryptoSession = (byte[]) bArr.clone();
            this.securityLevel = str;
            report("decoder crypto session created; " + binding());
        }
    }

    synchronized void responseSession(byte[] bArr) {
        if (!this.closed && bArr != null) {
            this.responseSession = (byte[]) bArr.clone();
            report("platform license response installed; " + binding());
        }
    }

    synchronized void request(ExoMediaDrm.KeyRequest keyRequest, List<?> list, int i) {
        if (!this.closed && keyRequest != null) {
            String licenseServerUrl = keyRequest.getLicenseServerUrl();
            int requestType = keyRequest.getRequestType();
            int size = list == null ? -1 : list.size();
            boolean z = (licenseServerUrl == null || licenseServerUrl.isEmpty()) ? false : true;
            report("platform license request; keyType=" + i + " requestType=" + requestType + " schemeCount=" + size + " requestUrlPresent=" + z + " requestUrlIsConfigured=" + "https://spclient.wg.spotify.com/widevine-license/v1/audio/license".equals(licenseServerUrl));
        }
    }

    /**
     * Returns the platform DRM session id that holds the installed licence, or null when no
     * licence has been installed yet. The session id comes from the licence response when it is
     * known, otherwise from the decoder crypto session.
     */
    synchronized byte[] licensedSession() {
        byte[] session = this.responseSession != null ? this.responseSession : this.cryptoSession;
        return session == null ? null : (byte[]) session.clone();
    }

    private String binding() {
        String string;
        byte[] bArr;
        byte[] bArr2 = this.cryptoSession;
        if (bArr2 == null || (bArr = this.responseSession) == null) {
            string = "unknown";
        } else {
            string = Boolean.toString(Arrays.equals(bArr2, bArr));
        }
        return "cryptoMatchesLicenseSession=" + string + " sessionSecurityLevel=" + this.securityLevel + " boundKidUsable=" + match(this.queuedId, this.cryptoSession);
    }

    synchronized void container(byte[] bArr) {
        if (!this.closed && bArr != null) {
            Iterator<byte[]> it = this.containerIds.iterator();
            while (it.hasNext()) {
                if (Arrays.equals(it.next(), bArr)) {
                    return;
                }
            }
            if (this.containerIds.size() < 32) {
                this.containerIds.add((byte[]) bArr.clone());
            }
        }
    }

    synchronized void statuses(byte[] bArr, List<ExoMediaDrm.KeyStatus> list, boolean z) {
        Session next;
        if (!this.closed && bArr != null && list != null) {
            Iterator<Session> it = this.sessions.iterator();
            do {
                if (!it.hasNext()) {
                    next = null;
                    break;
                }
                next = it.next();
            } while (!Arrays.equals(next.id, bArr));
            if (next != null) {
                this.sessions.remove(next);
            }
            if (this.sessions.size() == 4) {
                this.sessions.remove(0);
            }
            Session session = new Session((byte[]) bArr.clone());
            for (ExoMediaDrm.KeyStatus keyStatus : list) {
                if (session.keys.size() == 32) {
                    break;
                }
                byte[] keyId = keyStatus.getKeyId();
                if (keyId != null && keyId.length == 16) {
                    session.keys.add(new Key((byte[]) keyId.clone(), keyStatus.getStatusCode()));
                }
            }
            this.sessions.add(session);
            this.licensedMatch = match(this.queuedId);
            report("license key status; newUsable=" + z + " " + describe());
        }
    }

    synchronized void sessionClosed(final byte[] bArr) {
        this.sessions.removeIf(new Predicate() {
            @Override
            public final boolean test(Object obj) {
                return Arrays.equals(((ProtectedCryptoAudit.Session) obj).id, bArr);
            }
        });
        this.licensedMatch = match(this.queuedId);
    }

    synchronized void policy(Map<String, String> map) {
        if (!this.closed && map != null) {
            report("license policy; licenseSeconds=" + number(map.get("LicenseDurationRemaining")) + " playbackSeconds=" + number(map.get("PlaybackDurationRemaining")));
        }
    }

    synchronized void queued(CryptoInfo cryptoInfo, long j) {
        Iterator<byte[]> it = this.containerIds.iterator();
        boolean z = false;
        String string;
        int i;
        if (this.closed) {
            return;
        }
        this.queues++;
        if (cryptoInfo == null) {
            this.malformed++;
            report("secure input metadata missing");
            return;
        }
        this.mode = cryptoInfo.mode;
        this.subsamples = cryptoInfo.numSubSamples;
        this.ivBytes = cryptoInfo.iv == null ? -1 : cryptoInfo.iv.length;
        this.encryptedBlocks = cryptoInfo.encryptedBlocks;
        this.clearBlocks = cryptoInfo.clearBlocks;
        this.queuedBytes = j;
        try {
            MediaCodec.CryptoInfo frameworkCryptoInfo = cryptoInfo.getFrameworkCryptoInfo();
            String string2 = Boolean.toString(frameworkCryptoInfo.numSubSamples == cryptoInfo.numSubSamples && frameworkCryptoInfo.mode == cryptoInfo.mode && Arrays.equals(frameworkCryptoInfo.key, cryptoInfo.key) && Arrays.equals(frameworkCryptoInfo.iv, cryptoInfo.iv) && Arrays.equals(frameworkCryptoInfo.numBytesOfClearData, cryptoInfo.numBytesOfClearData) && Arrays.equals(frameworkCryptoInfo.numBytesOfEncryptedData, cryptoInfo.numBytesOfEncryptedData));
            this.frameworkMatch = string2;
            if (string2.equals("false")) {
                this.frameworkMismatches++;
            }
            while (true) {
                if (!it.hasNext()) {
                    z = false;
                    break;
                } else if (Arrays.equals(it.next(), cryptoInfo.key)) {
                    z = true;
                    break;
                }
            }
        } catch (Throwable unused) {
            this.frameworkMatch = "unknown";
        }
        this.clearBytes = total(cryptoInfo.numBytesOfClearData, this.subsamples);
        long j2 = total(cryptoInfo.numBytesOfEncryptedData, this.subsamples);
        this.encryptedBytes = j2;
        boolean z2 = this.subsamples > 0 && this.clearBytes >= 0 && j2 >= 0 && cryptoInfo.key != null && cryptoInfo.key.length == 16 && this.ivBytes == 16 && ((i = this.mode) == 1 || i == 2);
        if (!z2) {
            this.malformed++;
        }
        it = this.containerIds.iterator();
        String string3 = this.containerIds.isEmpty() ? "unknown" : Boolean.toString(z);
        this.containerMatch = string3;
        if (string3.equals("false")) {
            this.idMismatches++;
        }
        if (!Arrays.equals(this.queuedId, cryptoInfo.key)) {
            this.queuedId = cryptoInfo.key == null ? null : (byte[]) cryptoInfo.key.clone();
        }
        this.licensedMatch = match(cryptoInfo.key);
        if (j >= 0) {
            long j3 = this.clearBytes;
            if (j3 >= 0) {
                long j4 = this.encryptedBytes;
                if (j4 < 0) {
                    string = "unknown";
                } else {
                    string = Boolean.toString(j3 + j4 == j);
                }
            } else {
                string = "unknown";
            }
        } else {
            string = "unknown";
        }
        this.sizesMatch = string;
        if (string.equals("false")) {
            this.sizeMismatches++;
        }
        if (!this.metadataReported || !z2 || this.containerMatch.equals("false") || this.sizesMatch.equals("false")) {
            if (!this.metadataReported || this.malformed + this.idMismatches + this.sizeMismatches <= 3) {
                report("secure input metadata; " + describe());
            }
            this.metadataReported = true;
        }
    }

    private String match(byte[] bArr) {
        if (bArr == null || this.sessions.isEmpty()) {
            return "unknown";
        }
        Iterator<Session> it = this.sessions.iterator();
        while (it.hasNext()) {
            for (Key key : it.next().keys) {
                if (key.status == 0 && Arrays.equals(key.id, bArr)) {
                    return "true";
                }
            }
        }
        return "false";
    }

    private String match(byte[] bArr, byte[] bArr2) {
        if (bArr != null && bArr2 != null && !this.sessions.isEmpty()) {
            for (Session session : this.sessions) {
                if (Arrays.equals(session.id, bArr2)) {
                    for (Key key : session.keys) {
                        if (key.status == 0 && Arrays.equals(key.id, bArr)) {
                            return "true";
                        }
                    }
                    return "false";
                }
            }
        }
        return "unknown";
    }

    synchronized String describe() {
        int i;
        int i2;
        int i3;
        int i4;
        int i5;
        int size;
        int i6;
        Iterator<Session> it = this.sessions.iterator();
        i = 0;
        i2 = 0;
        i3 = 0;
        i4 = 0;
        i5 = 0;
        while (it.hasNext()) {
            for (Key key : it.next().keys) {
                if (key.status == 0) {
                    i++;
                } else if (key.status == 1) {
                    i2++;
                } else if (key.status == 2) {
                    i3++;
                } else if (key.status == 3) {
                    i4++;
                } else {
                    i5++;
                }
            }
        }
        size = this.sessions.size();
        i6 = this.mode;
        return "statusSessions=" + size + " usable=" + i + " expired=" + i2 + " outputBlocked=" + i3 + " pending=" + i4 + " otherStatus=" + i5 + " mode=" + (i6 == 1 ? "AES_CTR" : i6 == 2 ? "AES_CBC" : "unknown") + " subSamples=" + this.subsamples + " ivBytes=" + this.ivBytes + " pattern=" + this.encryptedBlocks + "/" + this.clearBlocks + " clearBytes=" + this.clearBytes + " encryptedBytes=" + this.encryptedBytes + " queuedBytes=" + this.queuedBytes + " sizesMatch=" + this.sizesMatch + " kidMatchesContainer=" + this.containerMatch + " kidLicensedUsable=" + this.licensedMatch + " metadataQueues=" + this.queues + " malformed=" + this.malformed + " idMismatches=" + this.idMismatches + " sizeMismatches=" + this.sizeMismatches + " frameworkCryptoMatches=" + this.frameworkMatch + " frameworkMismatches=" + this.frameworkMismatches + " " + binding();
    }

    synchronized void close() {
        this.closed = true;
        this.sessions.clear();
        this.containerIds.clear();
        this.queuedId = null;
        this.cryptoSession = null;
        this.responseSession = null;
        this.licensedMatch = "unknown";
    }

    private void report(String str) {
        try {
            this.reporter.accept(str);
        } catch (Throwable unused) {
        }
    }

    private static long total(int[] iArr, int i) {
        if (i <= 0 || i > 65536 || (iArr != null && iArr.length < i)) {
            return -1L;
        }
        long j = 0;
        if (iArr == null) {
            return 0L;
        }
        for (int i2 = 0; i2 < i; i2++) {
            int i3 = iArr[i2];
            if (i3 < 0) {
                return -1L;
            }
            j += (long) i3;
        }
        return j;
    }

    private static String number(String str) {
        return (str == null || !str.matches("[0-9]{1,12}")) ? "unavailable" : str;
    }

    static final class Session {
        final byte[] id;
        final List<Key> keys = new ArrayList();

        Session(byte[] bArr) {
            this.id = bArr;
        }
    }

    private static final class Key {
        final byte[] id;
        final int status;

        Key(byte[] bArr, int i) {
            this.id = bArr;
            this.status = i;
        }
    }
}
