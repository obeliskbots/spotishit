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

import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import java.io.IOException;
import java.util.function.Consumer;

final class ProtectedSamples {
    private final ProtectedCryptoAudit audit;
    volatile long clear;
    volatile long encrypted;
    volatile long firstEncryptedUs;
    private final Consumer<String> report;

    ProtectedSamples(Consumer<String> consumer) {
        this(consumer, null);
    }

    ProtectedSamples(Consumer<String> consumer, ProtectedCryptoAudit protectedCryptoAudit) {
        this.firstEncryptedUs = -1L;
        this.report = consumer;
        this.audit = protectedCryptoAudit;
    }

    ExtractorsFactory factory() {
        return new ExtractorsFactory() {
            public final Extractor[] createExtractors() {
                return m22lambda$factory$0$commusicspotuistreamProtectedSamples();
            }
        };
    }

    /* synthetic */ Extractor[] m22lambda$factory$0$commusicspotuistreamProtectedSamples() {
        Extractor[] extractorArrCreateExtractors = new DefaultExtractorsFactory().createExtractors();
        for (int i = 0; i < extractorArrCreateExtractors.length; i++) {
            extractorArrCreateExtractors[i] = wrap(extractorArrCreateExtractors[i]);
        }
        return extractorArrCreateExtractors;
    }

    Extractor wrap(final Extractor extractor) {
        return new Extractor() {
            public boolean sniff(ExtractorInput extractorInput) throws IOException {
                return extractor.sniff(extractorInput);
            }

            public void seek(long j, long j2) {
                extractor.seek(j, j2);
            }

            public void release() {
                extractor.release();
            }

            public int read(ExtractorInput extractorInput, PositionHolder positionHolder) throws IOException {
                return extractor.read(extractorInput, positionHolder);
            }

            public void init(final ExtractorOutput extractorOutput) {
                extractor.init(new ExtractorOutput() {
                    public void endTracks() {
                        extractorOutput.endTracks();
                    }

                    public void seekMap(SeekMap seekMap) {
                        extractorOutput.seekMap(seekMap);
                    }

                    public TrackOutput track(int i, int i2) {
                        TrackOutput trackOutputTrack = extractorOutput.track(i, i2);
                        return i2 == 1 ? ProtectedSamples.this.wrap(trackOutputTrack) : trackOutputTrack;
                    }
                });
            }
        };
    }

    TrackOutput wrap(final TrackOutput trackOutput) {
        return new TrackOutput() {
            public void durationUs(long j) {
                trackOutput.durationUs(j);
            }

            public void format(Format format) {
                ProtectedSamples.this.report.accept("audio input format; DRM metadata=" + (format.drmInitData != null));
                trackOutput.format(format);
            }

            public int sampleData(DataReader dataReader, int i, boolean z, int i2) throws IOException {
                return trackOutput.sampleData(dataReader, i, z, i2);
            }

            public void sampleData(ParsableByteArray parsableByteArray, int i, int i2) {
                trackOutput.sampleData(parsableByteArray, i, i2);
            }

            public void sampleMetadata(long j, int i, int i2, int i3, TrackOutput.CryptoData cryptoData) {
                if ((1073741824 & i) == 0) {
                    ProtectedSamples.this.clear++;
                } else {
                    if (cryptoData == null) {
                        throw new IllegalStateException("encrypted audio crypto metadata missing");
                    }
                    if (ProtectedSamples.this.audit != null) {
                        try {
                            ProtectedSamples.this.audit.container(cryptoData.encryptionKey);
                        } catch (Throwable unused) {
                        }
                    }
                    ProtectedSamples.this.encrypted++;
                    if (ProtectedSamples.this.firstEncryptedUs < 0) {
                        ProtectedSamples.this.firstEncryptedUs = j;
                        ProtectedSamples.this.report.accept("encrypted AAC sample routing observed; firstEncryptedMs=" + (j / 1000));
                    }
                }
                trackOutput.sampleMetadata(j, i, i2, i3, cryptoData);
            }
        };
    }

    String describe() {
        return "clearInputSamples=" + this.clear + " encryptedInputSamples=" + this.encrypted + " firstEncryptedMs=" + (this.firstEncryptedUs < 0 ? -1L : this.firstEncryptedUs / 1000);
    }
}
