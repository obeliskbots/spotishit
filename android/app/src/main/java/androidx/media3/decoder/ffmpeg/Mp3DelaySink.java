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

package androidx.media3.decoder.ffmpeg;

import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;

/**
 * Leaves out the decoder delay of MP3, the 529 samples an MP3 decoder gives before the first
 * encoded one. Android's decoder removes them and adds as much silence at the end, so that the
 * trim values of a file fit its output. FFmpeg does neither, so the values are moved instead,
 * which gives the same samples.
 */
final class Mp3DelaySink extends ForwardingAudioSink {
  private static final int DECODER_DELAY = 529;

  private boolean mp3;

  Mp3DelaySink(AudioSink sink) {
    super(sink);
  }

  /** Sets whether the audio that follows comes from an MP3 decoder. */
  void setMp3(boolean mp3) {
    this.mp3 = mp3;
  }

  @Override
  public void configure(
      Format inputFormat, int specifiedBufferSize, @Nullable int[] outputChannels)
      throws ConfigurationException {
    super.configure(
        mp3 ? withoutDecoderDelay(inputFormat) : inputFormat, specifiedBufferSize, outputChannels);
  }

  /* package */ static Format withoutDecoderDelay(Format format) {
    return format
        .buildUpon()
        .setEncoderDelay(format.encoderDelay + DECODER_DELAY)
        .setEncoderPadding(Math.max(0, format.encoderPadding - DECODER_DELAY))
        .build();
  }
}
