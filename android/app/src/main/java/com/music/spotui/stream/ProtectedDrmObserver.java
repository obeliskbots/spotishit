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

import androidx.media3.exoplayer.drm.ExoMediaDrm;
import androidx.media3.exoplayer.drm.FrameworkCryptoConfig;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

final class ProtectedDrmObserver {
    private ProtectedDrmObserver() {
    }

    static ExoMediaDrm wrap(final ExoMediaDrm exoMediaDrm, final ProtectedCryptoAudit protectedCryptoAudit) {
        final AtomicReference atomicReference = new AtomicReference();
        final ExoMediaDrm[] exoMediaDrmArr = {null};
        final ExoMediaDrm.OnKeyStatusChangeListener onKeyStatusChangeListener = new ExoMediaDrm.OnKeyStatusChangeListener() {
            public final void onKeyStatusChange(ExoMediaDrm exoMediaDrm2, byte[] bArr, List list, boolean z) {
                ProtectedDrmObserver.lambda$wrap$0(protectedCryptoAudit, atomicReference, exoMediaDrmArr, exoMediaDrm2, bArr, list, z);
            }
        };
        exoMediaDrmArr[0] = (ExoMediaDrm) Proxy.newProxyInstance(ExoMediaDrm.class.getClassLoader(), new Class[]{ExoMediaDrm.class}, new InvocationHandler() {
            @Override
            public final Object invoke(Object obj, Method method, Object[] objArr) throws Throwable {
                return ProtectedDrmObserver.lambda$wrap$1(atomicReference, exoMediaDrm, onKeyStatusChangeListener, protectedCryptoAudit, obj, method, objArr);
            }
        });
        try {
            exoMediaDrm.setOnKeyStatusChangeListener(onKeyStatusChangeListener);
        } catch (RuntimeException unused) {
        }
        return exoMediaDrmArr[0];
    }

    static /* synthetic */ void lambda$wrap$0(ProtectedCryptoAudit protectedCryptoAudit, AtomicReference atomicReference, ExoMediaDrm[] exoMediaDrmArr, ExoMediaDrm exoMediaDrm, byte[] bArr, List list, boolean z) {
        try {
            protectedCryptoAudit.statuses(bArr, list, z);
        } catch (Throwable unused) {
        }
        ExoMediaDrm.OnKeyStatusChangeListener onKeyStatusChangeListener = (ExoMediaDrm.OnKeyStatusChangeListener) atomicReference.get();
        if (onKeyStatusChangeListener != null) {
            onKeyStatusChangeListener.onKeyStatusChange(exoMediaDrmArr[0], bArr, list, z);
        }
    }

    static /* synthetic */ Object lambda$wrap$1(AtomicReference atomicReference, ExoMediaDrm exoMediaDrm, ExoMediaDrm.OnKeyStatusChangeListener onKeyStatusChangeListener, ProtectedCryptoAudit protectedCryptoAudit, Object obj, Method method, Object[] objArr) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            if (method.getName().equals("equals")) {
                return Boolean.valueOf(obj == objArr[0]);
            }
            return method.getName().equals("hashCode") ? Integer.valueOf(System.identityHashCode(obj)) : "ProtectedDrmObserver";
        }
        if (method.getName().equals("setOnKeyStatusChangeListener")) {
            atomicReference.set((ExoMediaDrm.OnKeyStatusChangeListener) objArr[0]);
            exoMediaDrm.setOnKeyStatusChangeListener(onKeyStatusChangeListener);
            return null;
        }
        try {
            Object objInvoke = method.invoke(exoMediaDrm, objArr);
            try {
                if (method.getName().equals("provideKeyResponse")) {
                    protectedCryptoAudit.responseSession((byte[]) objArr[0]);
                    protectedCryptoAudit.policy(exoMediaDrm.queryKeyStatus((byte[]) objArr[0]));
                } else if (method.getName().equals("createCryptoConfig") && (objInvoke instanceof FrameworkCryptoConfig)) {
                    FrameworkCryptoConfig frameworkCryptoConfig = (FrameworkCryptoConfig) objInvoke;
                    String string = "unavailable";
                    try {
                        Field declaredField = exoMediaDrm.getClass().getDeclaredField("mediaDrm");
                        declaredField.setAccessible(true);
                        Object obj2 = declaredField.get(exoMediaDrm);
                        string = Integer.toString(((Number) obj2.getClass().getMethod("getSecurityLevel", byte[].class).invoke(obj2, frameworkCryptoConfig.sessionId)).intValue());
                    } catch (Throwable unused) {
                    }
                    protectedCryptoAudit.cryptoSession(frameworkCryptoConfig.sessionId, string);
                } else if (method.getName().equals("getKeyRequest") && (objInvoke instanceof ExoMediaDrm.KeyRequest)) {
                    protectedCryptoAudit.request((ExoMediaDrm.KeyRequest) objInvoke, (List) objArr[1], ((Number) objArr[2]).intValue());
                } else if (method.getName().equals("closeSession")) {
                    protectedCryptoAudit.sessionClosed((byte[]) objArr[0]);
                }
            } catch (Throwable unused2) {
            }
            return objInvoke;
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
