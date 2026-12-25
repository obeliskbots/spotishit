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
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import java.util.List;
import java.util.function.BooleanSupplier;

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

  private final Mp3DelaySink audioSink;

  private volatile BooleanSupplier offloadAllowed = () -> true;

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
    this(new Mp3DelaySink(audioSink), eventHandler, eventListener);
  }

  private FfmpegAudioRenderer(
      Mp3DelaySink audioSink,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener) {
    super(eventHandler, eventListener, audioSink);
    this.audioSink = audioSink;
  }

  /**
   * Tells the renderer when its player may use hardware offload. While it may not, the renderer
   * also decodes formats the platform could offload (see {@link #decodesInProcess}). The player
   * asks its renderers again whenever its track selection parameters change.
   */
  public void setOffloadAllowed(BooleanSupplier allowed) {
    offloadAllowed = allowed;
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    // Spotishit: this renderer is placed before the platform decoder renderer, and it declines
    // every format a platform decoder can handle, except the formats described at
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
   * Returns true for audio that this renderer decodes in the app's own process although a platform
   * decoder exists: the format is one of {@link #suitsInProcess}, the platform would not use a
   * hardware-accelerated decoder for it, and the player does not play it through hardware offload.
   *
   * <p>The platform's software decoders run in the shared media codec process, so every buffer
   * travels between processes twice. On a Pixel 7a playing 16-bit 44.1 kHz FLAC, decoding here
   * took about 21 ms of processor time per second of playback, against about 126 ms through the
   * media codec process (the app's codec and playback threads plus that process). A format the
   * platform can offload belongs to the platform renderer as long as the player allows offload; a
   * song that is decoded anyway, for an effect or a transition, is decoded here.
   */
  /* package */ boolean decodesInProcess(Format format) {
    return decodesInProcess(
        suitsInProcess(format),
        () -> {
          try {
            return offloadAllowed.getAsBoolean()
                && audioSink.getFormatOffloadSupport(format).isFormatSupported;
          } catch (Throwable ignored) {
            return true;
          }
        },
        () -> platformUsesHardware(format));
  }

  /**
   * The decision behind {@link #decodesInProcess(Format)}. The platform is asked about offload
   * and hardware decoders only for formats that suit this renderer.
   */
  /* package */ static boolean decodesInProcess(
      boolean suitable,
      BooleanSupplier platformOffloads,
      BooleanSupplier platformUsesHardware) {
    return suitable && !platformOffloads.getAsBoolean() && !platformUsesHardware.getAsBoolean();
  }

  /**
   * Whether FFmpeg gives the same result as the platform's software decoder for {@code format}.
   * That holds for unencrypted FLAC and ALAC, whose decoded samples are identical, for MP3 with
   * its decoder delay left out ({@link Mp3DelaySink}), for Opus and Vorbis, and for the AAC of
   * songs ({@link #isPlainAac}).
   */
  /* package */ static boolean suitsInProcess(Format format) {
    String mimeType = format.sampleMimeType;
    if (mimeType == null || format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return false;
    }
    switch (mimeType) {
      case MimeTypes.AUDIO_FLAC:
      case MimeTypes.AUDIO_ALAC:
      case MimeTypes.AUDIO_MPEG:
        return true;
      case MimeTypes.AUDIO_OPUS:
      case MimeTypes.AUDIO_VORBIS:
        return !format.initializationData.isEmpty();
      case MimeTypes.AUDIO_AAC:
        return isPlainAac(format);
      default:
        return false;
    }
  }

  /**
   * Whether {@code format} is AAC-LC in mono or stereo from an MP4 file. A loud song exceeds full
   * scale once it is decoded; the native decoder turns it down around such peaks as Android's
   * decoder does. Left to the platform are the extended AAC profiles, of which a low sample rate
   * can be a sign, and streams outside MP4, where broadcasters may add loudness data that only
   * Android's decoder follows.
   */
  private static boolean isPlainAac(Format format) {
    return "mp4a.40.2".equals(format.codecs)
        && (MimeTypes.AUDIO_MP4.equals(format.containerMimeType)
            || MimeTypes.VIDEO_MP4.equals(format.containerMimeType))
        && format.sampleRate >= 32_000
        && format.sampleRate <= 48_000
        && (format.channelCount == 1 || format.channelCount == 2)
        && !format.initializationData.isEmpty();
  }

  /**
   * Returns true when a platform (MediaCodec) decoder reports that it can decode {@code format}.
   * Any error while querying the platform counts as false, which keeps FFmpeg as the fallback.
   */
  private static boolean platformDecoderSupports(Format format) {
    try {
      android.content.Context context = com.music.spotui.MyApplication.getInstance();
      if (context == null) {
        return false;
      }
      for (MediaCodecInfo info : platformDecoders(format)) {
        if (info.isFormatSupported(context, format)) {
          return true;
        }
      }
    } catch (Throwable ignored) {
      // Fall through to FFmpeg.
    }
    return false;
  }

  /** Whether the platform renderer would decode {@code format} with a hardware decoder. */
  private static boolean platformUsesHardware(Format format) {
    try {
      android.content.Context context = com.music.spotui.MyApplication.getInstance();
      return context != null && opensHardwareDecoder(context, platformDecoders(format), format);
    } catch (Throwable ignored) {
      return false;
    }
  }

  /**
   * Whether the platform renderer, given the {@code decoders} of a phone in their order, opens a
   * hardware-accelerated one for {@code format}. It opens the first that can decode the format. Some
   * phones list a decoder of their manufacturer behind Android's software decoder; that one is
   * marked as hardware and never used.
   */
  /* package */ static boolean opensHardwareDecoder(
      android.content.Context context, List<MediaCodecInfo> decoders, Format format) {
    return !decoders.isEmpty()
        && MediaCodecUtil.getDecoderInfosSortedByFormatSupport(context, decoders, format).get(0)
            .hardwareAccelerated;
  }

  private static List<MediaCodecInfo> platformDecoders(Format format)
      throws MediaCodecUtil.DecoderQueryException {
    return MediaCodecUtil.getDecoderInfos(
        checkNotNull(format.sampleMimeType), /* secure= */ false, /* tunneling= */ false);
  }

  @Override
  public @AdaptiveSupport int supportsMixedMimeTypeAdaptation() {
    return ADAPTIVE_NOT_SEAMLESS;
  }

  @Override
  protected FfmpegAudioDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws FfmpegDecoderException {
    TraceUtil.beginSection("createFfmpegAudioDecoder");
    audioSink.setMp3(MimeTypes.AUDIO_MPEG.equals(format.sampleMimeType));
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
