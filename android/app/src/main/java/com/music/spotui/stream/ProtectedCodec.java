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
import androidx.media3.decoder.CryptoInfo;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

public final class ProtectedCodec {
    private static volatile Trace activeTrace;
    private static final ThreadLocal<Boolean> CREATING = new ThreadLocal<>();
    private static WeakReference<ExoPlayer> prepared = new WeakReference<>(null);

    private ProtectedCodec() {
    }

    static void creating(boolean z) {
        if (z) {
            CREATING.set(Boolean.TRUE);
        } else {
            CREATING.remove();
        }
    }

    static boolean scoped() {
        return Boolean.TRUE.equals(CREATING.get());
    }

    static boolean compatible(ExoPlayer exoPlayer) {
        return prepared.get() == exoPlayer;
    }

    static void remember(ExoPlayer exoPlayer) {
        prepared = new WeakReference<>(exoPlayer);
    }

    static void tracing(Trace trace) {
        activeTrace = trace;
    }

    static void clear(Trace trace) {
        if (activeTrace == trace) {
            activeTrace = null;
        }
    }

    static List<String> ranked(List<String> list) {
        ArrayList arrayList = new ArrayList(list);
        arrayList.sort(Comparator.comparingInt(new ToIntFunction() {
            @Override
            public final int applyAsInt(Object obj) {
                return ProtectedCodec.lambda$ranked$0((String) obj);
            }
        }));
        return arrayList;
    }

    static /* synthetic */ int lambda$ranked$0(String str) {
        return str.equals("c2.android.aac.decoder") ? 1 : 0;
    }

    public static void configure(Object obj) {
        if (scoped()) {
            DefaultRenderersFactory defaultRenderersFactory = (DefaultRenderersFactory) obj;
            defaultRenderersFactory.forceDisableMediaCodecAsynchronousQueueing();
            defaultRenderersFactory.experimentalSetMediaCodecAsyncCryptoFlagEnabled(false);
            defaultRenderersFactory.setEnableDecoderFallback(true);
            defaultRenderersFactory.setMediaCodecSelector(new MediaCodecSelector() {
                public final List getDecoderInfos(String str, boolean z, boolean z2) throws MediaCodecUtil.DecoderQueryException {
                    return ProtectedCodec.lambda$configure$2(str, z, z2);
                }
            });
        }
    }

    static /* synthetic */ List lambda$configure$2(String str, boolean z, boolean z2) throws MediaCodecUtil.DecoderQueryException {
        List decoderInfos = MediaCodecSelector.DEFAULT.getDecoderInfos(str, z, z2);
        Trace trace = activeTrace;
        if (trace == null || !"audio/mp4a-latm".equals(str)) {
            return decoderInfos;
        }
        ArrayList arrayList = new ArrayList(decoderInfos);
        arrayList.sort(Comparator.comparingInt(new ToIntFunction() {
            @Override
            public final int applyAsInt(Object obj) {
                return ProtectedCodec.lambda$configure$1((MediaCodecInfo) obj);
            }
        }));
        ArrayList arrayList2 = new ArrayList();
        Iterator it = arrayList.iterator();
        while (it.hasNext()) {
            arrayList2.add(((MediaCodecInfo) it.next()).name);
        }
        trace.report("eligible AAC decoders=" + String.valueOf(arrayList2) + " requiresSecure=" + z);
        return arrayList;
    }

    static /* synthetic */ int lambda$configure$1(MediaCodecInfo mediaCodecInfo) {
        return mediaCodecInfo.name.equals("c2.android.aac.decoder") ? 1 : 0;
    }

    public static Object adapterFactory(Object obj) {
        if (!scoped()) {
            return obj;
        }
        final MediaCodecAdapter.Factory factory = (MediaCodecAdapter.Factory) obj;
        return new MediaCodecAdapter.Factory() {
            public final MediaCodecAdapter createAdapter(MediaCodecAdapter.Configuration configuration) throws IOException {
                return ProtectedCodec.lambda$adapterFactory$3(factory, configuration);
            }
        };
    }

    static /* synthetic */ MediaCodecAdapter lambda$adapterFactory$3(MediaCodecAdapter.Factory factory, MediaCodecAdapter.Configuration configuration) throws IOException {
        MediaCodecAdapter mediaCodecAdapterCreateAdapter = factory.createAdapter(configuration);
        Trace trace = activeTrace;
        if (trace == null || !"audio/mp4a-latm".equals(configuration.format.sampleMimeType)) {
            return mediaCodecAdapterCreateAdapter;
        }
        String str = configuration.codecInfo.name;
        boolean z = configuration.crypto != null;
        trace.report("AAC codec configured=" + str + " cryptoAttached=" + z + " secureDecoder=" + configuration.codecInfo.secure);
        String str2 = ProtectedCodecDetails.format(configuration.mediaFormat);
        StringBuilder sb = new StringBuilder("AAC codec input configuration: ");
        sb.append(str2);
        trace.report(sb.toString());
        if (trace.comparison != null) {
            trace.comparison.configured(configuration.mediaFormat);
        }
        return wrap(mediaCodecAdapterCreateAdapter, trace);
    }

    static MediaCodecAdapter wrap(final MediaCodecAdapter mediaCodecAdapter, final Trace trace) {
        final HashMap map = new HashMap();
        return (MediaCodecAdapter) Proxy.newProxyInstance(MediaCodecAdapter.class.getClassLoader(), new Class[]{MediaCodecAdapter.class}, new InvocationHandler() {
            @Override
            public final Object invoke(Object obj, Method method, Object[] objArr) throws Throwable {
                return ProtectedCodec.lambda$wrap$4(trace, map, mediaCodecAdapter, obj, method, objArr);
            }
        });
    }

    static /* synthetic */ Object lambda$wrap$4(Trace trace, Map map, MediaCodecAdapter mediaCodecAdapter, Object obj, Method method, Object[] objArr) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            if (method.getName().equals("equals")) {
                return Boolean.valueOf(obj == objArr[0]);
            }
            return method.getName().equals("hashCode") ? Integer.valueOf(System.identityHashCode(obj)) : "ProtectedMediaCodecAdapter";
        }
        String name = method.getName();
        if (name.equals("queueSecureInputBuffer") && activeTrace == trace && trace.audit != null) {
            try {
                ByteBuffer byteBuffer = (ByteBuffer) map.get(Integer.valueOf(((Number) objArr[0]).intValue()));
                trace.audit.queued((CryptoInfo) objArr[2], byteBuffer == null ? -1L : byteBuffer.limit() - ((Number) objArr[1]).intValue());
                if (trace.comparison != null) {
                    trace.comparison.capture((CryptoInfo) objArr[2], byteBuffer, ((Number) objArr[1]).intValue(), ((Number) objArr[3]).longValue());
                }
            } catch (Throwable unused) {
            }
        }
        try {
            Object objInvoke = method.invoke(mediaCodecAdapter, objArr);
            if (name.equals("getInputBuffer")) {
                map.put(Integer.valueOf(((Number) objArr[0]).intValue()), (ByteBuffer) objInvoke);
            } else if (name.equals("queueSecureInputBuffer") || name.equals("queueInputBuffer")) {
                map.remove(Integer.valueOf(((Number) objArr[0]).intValue()));
            } else if (name.equals("flush") || name.equals("release")) {
                map.clear();
            }
            if (activeTrace == trace) {
                if (name.equals("getOutputFormat")) {
                    trace.report("AAC codec output format: " + ProtectedCodecDetails.format((MediaFormat) objInvoke));
                }
                if (name.equals("queueSecureInputBuffer")) {
                    trace.input(true, ((Number) objArr[3]).longValue());
                } else if (name.equals("queueInputBuffer")) {
                    trace.input(false, ((Number) objArr[3]).longValue());
                } else if (name.equals("dequeueOutputBufferIndex") && ((Number) objInvoke).intValue() >= 0) {
                    MediaCodec.BufferInfo bufferInfo = (MediaCodec.BufferInfo) objArr[0];
                    if (bufferInfo.size > 0) {
                        trace.output(bufferInfo.presentationTimeUs);
                    }
                }
                if (trace.metricsRequested.compareAndSet(true, false)) {
                    try {
                        trace.report("AAC codec metrics: " + ProtectedCodecDetails.metrics(mediaCodecAdapter.getMetrics()));
                    } catch (Throwable unused2) {
                        trace.report("AAC codec metrics unavailable");
                    }
                }
            }
            return objInvoke;
        } catch (InvocationTargetException e) {
            if (activeTrace == trace) {
                trace.report("codec operation failed=" + name + ProtectedCodecDetails.error(e.getCause()));
            }
            throw e.getCause();
        }
    }

    static final class Trace {
        final ProtectedCryptoAudit audit;
        volatile long clearInputs;
        final ProtectedNativeComparison comparison;
        private boolean encryptedOutputSeen;
        volatile long firstSecureUs;
        volatile long lastOutputUs;
        volatile long lastSecureUs;
        final AtomicBoolean metricsRequested;
        volatile long outputs;
        private final Consumer<String> reporter;
        volatile long secureInputs;

        Trace(Consumer<String> consumer) {
            this(consumer, null);
        }

        Trace(Consumer<String> consumer, ProtectedCryptoAudit protectedCryptoAudit) {
            this(consumer, protectedCryptoAudit, null);
        }

        Trace(Consumer<String> consumer, ProtectedCryptoAudit protectedCryptoAudit, ProtectedNativeComparison protectedNativeComparison) {
            this.metricsRequested = new AtomicBoolean();
            this.firstSecureUs = -1L;
            this.lastSecureUs = -1L;
            this.lastOutputUs = -1L;
            this.reporter = consumer;
            this.audit = protectedCryptoAudit;
            this.comparison = protectedNativeComparison;
        }

        void report(String str) {
            try {
                this.reporter.accept(str);
            } catch (Throwable unused) {
            }
        }

        void input(boolean z, long j) {
            if (z) {
                this.secureInputs++;
                this.lastSecureUs = j;
                if (this.firstSecureUs < 0) {
                    this.firstSecureUs = j;
                    report("first secure codec input; ptsMs=" + (j / 1000));
                    this.metricsRequested.set(true);
                    return;
                }
                return;
            }
            this.clearInputs++;
        }

        void output(long j) {
            this.outputs++;
            this.lastOutputUs = j;
            if (this.encryptedOutputSeen || this.firstSecureUs < 0 || j < this.firstSecureUs) {
                return;
            }
            this.encryptedOutputSeen = true;
            report("codec output reached encrypted input interval; ptsMs=" + (j / 1000) + " inputToOutputGapMs=" + ((j - this.firstSecureUs) / 1000) + " secureInputsAtFirstOutput=" + this.secureInputs);
            this.metricsRequested.set(true);
        }

        String describe() {
            return "secureCodecInputs=" + this.secureInputs + " clearCodecInputs=" + this.clearInputs + " codecOutputs=" + this.outputs + " firstSecurePtsMs=" + (this.firstSecureUs < 0 ? -1L : this.firstSecureUs / 1000) + " lastSecurePtsMs=" + (this.lastSecureUs < 0 ? -1L : this.lastSecureUs / 1000) + " lastCodecOutputPtsMs=" + (this.lastOutputUs < 0 ? -1L : this.lastOutputUs / 1000);
        }
    }
}
