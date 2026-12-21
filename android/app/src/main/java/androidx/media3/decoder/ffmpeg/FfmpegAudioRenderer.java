/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.decoder.ffmpeg;

import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED;
import static com.google.common.base.Preconditions.checkNotNull;

import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.AudioSink.SinkFormatSupport;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;

/** Decodes and renders audio using FFmpeg. */
@UnstableApi
public final class FfmpegAudioRenderer extends DecoderAudioRenderer<FfmpegAudioDecoder> {

  private static final String TAG = "FfmpegAudioRenderer";

  /** The default number of input and output buffers. */
  private static final int NUM_BUFFERS = 16;

  /** Reduced buffer count on low-RAM / few-core devices to shrink direct PCM buffer footprint. */
  private static final int LOW_END_NUM_BUFFERS = 6;

  /** The default input buffer size. */
  private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  private final AudioSink audioSink;

  private static int bufferCount() {
    try {
      android.content.Context ctx = com.music.spotui.MyApplication.getInstance();
      if (ctx != null && com.music.spotui.cache.BackgroundBudget.lowEndDevice(ctx)) {
        return LOW_END_NUM_BUFFERS;
      }
    } catch (Throwable ignored) {
    }
    return NUM_BUFFERS;
  }

  public FfmpegAudioRenderer() {
    this(/* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    this(
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder().setAudioProcessors(audioProcessors).build());
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    super(eventHandler, eventListener, audioSink);
    this.audioSink = audioSink;
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    // Spotishit: this renderer is placed before the platform decoder renderer, and it declines
    // every format a platform decoder can handle, except the lossless formats described at
    // decodesInProcess. Answering before FFmpegLibrary.isAvailable() keeps the FFmpeg libraries
    // (several megabytes) out of memory until a format needs them.
    if (MimeTypes.isAudio(mimeType) && !decodesInProcess(format) && platformDecoderSupports(format)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    }
    if (!FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    } else if (!FfmpegLibrary.supportsFormat(mimeType)
        || (!sinkSupportsFormat(format, C.ENCODING_PCM_16BIT)
            && !sinkSupportsFormat(format, C.ENCODING_PCM_FLOAT))) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    } else if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return C.FORMAT_UNSUPPORTED_DRM;
    } else {
      return C.FORMAT_HANDLED;
    }
  }

  /**
   * Returns true for FLAC and ALAC audio that this renderer decodes in the app's own process
   * although a platform decoder exists: no platform decoder for the format is hardware-accelerated,
   * and the platform cannot play the format through hardware offload.
   *
   * <p>The platform's software decoders run in the shared media codec process, so every buffer
   * travels between processes twice. On a Pixel 7a playing 16-bit 44.1 kHz FLAC, decoding here
   * took about 21 ms of processor time per second of playback, against about 126 ms through the
   * media codec process (the app's codec and playback threads plus that process). FFmpeg's FLAC
   * and ALAC decoders are lossless, so the decoded samples are identical. Formats the platform can offload stay with the
   * platform renderer, which uses offload whenever the player allows it.
   */
  private boolean decodesInProcess(Format format) {
    return decodesInProcess(
        format.sampleMimeType,
        format.cryptoType != C.CRYPTO_TYPE_NONE,
        () -> {
          try {
            return audioSink.getFormatOffloadSupport(format).isFormatSupported;
          } catch (Throwable ignored) {
            return true;
          }
        },
        () -> platformDecoderSupports(format, /* hardwareOnly= */ true));
  }

  /**
   * The decision behind {@link #decodesInProcess(Format)}. The platform is asked about offload
   * and hardware decoders only for FLAC and ALAC audio that is not encrypted.
   */
  /* package */ static boolean decodesInProcess(
      @Nullable String mimeType,
      boolean encrypted,
      java.util.function.BooleanSupplier platformOffloads,
      java.util.function.BooleanSupplier hardwareDecoderExists) {
    if (!MimeTypes.AUDIO_FLAC.equals(mimeType) && !MimeTypes.AUDIO_ALAC.equals(mimeType)) {
      return false;
    }
    return !encrypted && !platformOffloads.getAsBoolean() && !hardwareDecoderExists.getAsBoolean();
  }

  private static boolean platformDecoderSupports(Format format) {
    return platformDecoderSupports(format, /* hardwareOnly= */ false);
  }

  /**
   * Returns true when a platform (MediaCodec) decoder reports that it can decode {@code format};
   * with {@code hardwareOnly}, only hardware-accelerated decoders count. Any error while querying
   * the platform counts as false, which keeps FFmpeg as the fallback.
   */
  private static boolean platformDecoderSupports(Format format, boolean hardwareOnly) {
    try {
      android.content.Context context = com.music.spotui.MyApplication.getInstance();
      if (context == null) {
        return false;
      }
      for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo info :
          androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(
              checkNotNull(format.sampleMimeType),
              /* secure= */ false,
              /* tunneling= */ false)) {
        if ((!hardwareOnly || info.hardwareAccelerated) && info.isFormatSupported(context, format)) {
          return true;
        }
      }
    } catch (Throwable ignored) {
      // Fall through to FFmpeg.
    }
    return false;
  }

  @Override
  public @AdaptiveSupport int supportsMixedMimeTypeAdaptation() {
    return ADAPTIVE_NOT_SEAMLESS;
  }

  @Override
  protected FfmpegAudioDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws FfmpegDecoderException {
    TraceUtil.beginSection("createFfmpegAudioDecoder");
    int initialInputBufferSize =
        format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
    int buffers = bufferCount();
    FfmpegAudioDecoder decoder =
        new FfmpegAudioDecoder(
            format, buffers, buffers, initialInputBufferSize, shouldOutputFloat(format));
    TraceUtil.endSection();
    return decoder;
  }

  @Override
  protected Format getOutputFormat(FfmpegAudioDecoder decoder) {
    checkNotNull(decoder);
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(decoder.getChannelCount())
        .setSampleRate(decoder.getSampleRate())
        .setPcmEncoding(decoder.getEncoding())
        .build();
  }

  /**
   * Returns whether the renderer's {@link AudioSink} supports the PCM format that will be output
   * from the decoder for the given input format and requested output encoding.
   */
  private boolean sinkSupportsFormat(Format inputFormat, @C.PcmEncoding int pcmEncoding) {
    return sinkSupportsFormat(
        Util.getPcmFormat(pcmEncoding, inputFormat.channelCount, inputFormat.sampleRate));
  }

  private boolean shouldOutputFloat(Format inputFormat) {
    if (!sinkSupportsFormat(inputFormat, C.ENCODING_PCM_16BIT)) {
      // We have no choice because the sink doesn't support 16-bit integer PCM.
      return true;
    }

    @SinkFormatSupport
    int formatSupport =
        getSinkFormatSupport(
            Util.getPcmFormat(
                C.ENCODING_PCM_FLOAT, inputFormat.channelCount, inputFormat.sampleRate));
    switch (formatSupport) {
      case SINK_FORMAT_SUPPORTED_DIRECTLY:
        // AC-3 is always 16-bit, so there's no point using floating point. Assume that it's worth
        // using for all other formats.
        return !MimeTypes.AUDIO_AC3.equals(inputFormat.sampleMimeType);
      case SINK_FORMAT_UNSUPPORTED:
      case SINK_FORMAT_SUPPORTED_WITH_TRANSCODING:
      default:
        // Always prefer 16-bit PCM if the sink does not provide direct support for floating point.
        return false;
    }
  }
}
