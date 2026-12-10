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

import java.lang.reflect.Field;
import java.util.Map;

final class ProtectedBarsProbe {
    private ProtectedBarsProbe() {
    }

    static String describe() {
        long jMax;
        long jMin;
        int i;
        int i2;
        double d;
        Object objValueOf;
        try {
            Class<?> cls = Class.forName("com.music.spotui.play.PlayingBars");
            Object objValue = value(cls, null, "LOCK");
            long jNanoTime = System.nanoTime();
            synchronized (objValue) {
                jMax = 0;
                jMin = Long.MAX_VALUE;
                i = 0;
                i2 = 0;
                d = 0.0d;
                for (Object obj : ((Map) value(cls, null, "SOURCES")).values()) {
                    Class<?> cls2 = obj.getClass();
                    long jMax2 = Math.max(0L, (jNanoTime - ((Number) value(cls2, obj, "lastActive")).longValue()) / 1000000);
                    if (jMax2 <= 500 && ((Number) value(cls2, obj, "gain")).floatValue() > 0.001f) {
                        i++;
                        jMin = Math.min(jMin, jMax2);
                        jMax = Math.max(jMax, ((Number) value(cls2, obj, "total")).longValue());
                        if (Boolean.TRUE.equals(value(cls2, obj, "analyzing"))) {
                            i2++;
                            Object objValue2 = value(cls2, obj, "dsp");
                            for (double d2 : (double[]) value(objValue2.getClass(), objValue2, "power")) {
                                if (Double.isFinite(d2) && d2 > 0.0d) {
                                    d += d2;
                                }
                            }
                        }
                    }
                }
            }
            if (jMin == Long.MAX_VALUE) {
                jMin = -1;
            }
            long jRound = Math.round(Math.log10(d + 1.0E-12d) * 10.0d);
            if (i2 == 0) {
                objValueOf = "unknown";
            } else {
                objValueOf = Boolean.valueOf(d > 1.0E-8d);
            }
            return "existingDspFresh=" + i + " analyzing=" + i2 + " audioFrames=" + jMax + " feedAgeMs=" + jMin + " levelDb=" + jRound + " nonSilent=" + String.valueOf(objValueOf);
        } catch (Throwable unused) {
            return "existingDspLevel=unavailable";
        }
    }

    private static Object value(Class<?> cls, Object obj, String str) throws Exception {
        Field declaredField = cls.getDeclaredField(str);
        declaredField.setAccessible(true);
        return declaredField.get(obj);
    }
}
