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

#ifndef SPOTISHIT_PEAK_LIMITER_H_
#define SPOTISHIT_PEAK_LIMITER_H_

/**
 * Turns decoded audio down around peaks that exceed full scale, so that they are not cut off when
 * the samples are converted to 16 bits.
 *
 * The audio is held back by 15 ms. When a peak comes in, the volume goes down in a straight line
 * over that time, reaches the needed level exactly at the peak and recovers within about 50 ms
 * after it. Audio without such peaks passes through unchanged.
 */
class PeakLimiter {
 public:
  static const int MAX_CHANNELS = 8;

  /** Returns null when the format is not supported or memory is short. */
  static PeakLimiter* create(int sampleRate, int channelCount);

  /** Frees a limiter. Null is allowed. */
  static void destroy(PeakLimiter* limiter);

  /** Forgets the audio that is held back, for example after a seek. */
  void reset();

  /**
   * Takes the next frames, one array of samples per channel. Returns the number of finished
   * frames, which output() holds until the next call, or -1 when memory is short.
   */
  int process(const float* const* input, int frameCount);

  /** Returns the number of frames that were held back, now in output(), and resets the limiter. */
  int drain();

  const float* const* output() const { return samples_; }

 private:
  PeakLimiter() = default;
  bool ensureCapacity(int frameCount);
  int advance(int frameCount);
  bool measurePeaks(const float* const* input, int frameCount);
  float nextGain(float peak);
  void applyGains(int heldBefore, int frameCount);

  /* The place in needs_ and recent_ for a position up to one length too far. */
  int wrap(int position) const { return position > holdFrames_ ? position - holdFrames_ - 1 : position; }

  int channelCount_;
  int holdFrames_;
  float release_;
  /* The share of one reduction in the average over the hold time. */
  double share_;

  /* The held frames of each channel, followed by the frames of the current call. */
  float* samples_[MAX_CHANNELS];
  int heldFrames_;
  int finishedFrames_;
  int capacity_;

  /* The loudest sample of each incoming frame, which nextGain() turns into a volume. */
  float* gains_;

  /* The reductions that frames within the hold time need, as a queue with falling values. */
  struct Need { long long frame; float reduction; };
  Need* needs_;
  int firstNeed_;
  int needCount_;
  long long frame_;

  /* The last reductions with their release; their average is the current reduction. */
  float* recent_;
  int recentPosition_;
  int activeFrames_;
  float released_;
  double recentSum_;
};

#endif  // SPOTISHIT_PEAK_LIMITER_H_
