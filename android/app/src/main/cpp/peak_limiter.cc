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

#include "peak_limiter.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

namespace {

const float HOLD_SECONDS = 0.015f;
/* The time in which a reduction falls to a tenth. */
const float RELEASE_SECONDS = 0.05f;
/* A reduction below this (-100 dB) counts as none. */
const float SMALLEST_REDUCTION = 1e-5f;

template <typename T>
bool resize(T** array, int count) {
  T* resized = static_cast<T*>(realloc(*array, sizeof(T) * count));
  if (resized) *array = resized;
  return resized != nullptr;
}

}  // namespace

PeakLimiter* PeakLimiter::create(int sampleRate, int channelCount) {
  if (sampleRate <= 0 || channelCount < 1 || channelCount > MAX_CHANNELS) return nullptr;
  PeakLimiter* limiter = static_cast<PeakLimiter*>(calloc(1, sizeof(PeakLimiter)));
  if (!limiter) return nullptr;
  limiter->channelCount_ = channelCount;
  limiter->holdFrames_ = static_cast<int>(lroundf(HOLD_SECONDS * sampleRate));
  limiter->release_ = powf(0.1f, 1.0f / (RELEASE_SECONDS * sampleRate));
  const int window = limiter->holdFrames_ + 1;
  limiter->share_ = 1.0 / window;
  if (!resize(&limiter->needs_, window) || !resize(&limiter->recent_, window)) {
    destroy(limiter);
    return nullptr;
  }
  limiter->reset();
  return limiter;
}

void PeakLimiter::destroy(PeakLimiter* limiter) {
  if (!limiter) return;
  for (float* samples : limiter->samples_) free(samples);
  free(limiter->gains_);
  free(limiter->needs_);
  free(limiter->recent_);
  free(limiter);
}

void PeakLimiter::reset() {
  heldFrames_ = finishedFrames_ = 0;
  firstNeed_ = needCount_ = 0;
  frame_ = 0;
  memset(recent_, 0, sizeof(float) * (holdFrames_ + 1));
  recentPosition_ = activeFrames_ = 0;
  released_ = 0;
  recentSum_ = 0;
}

int PeakLimiter::process(const float* const* input, int frameCount) {
  if (!ensureCapacity(frameCount)) return -1;
  for (int channel = 0; channel < channelCount_; channel++) {
    memcpy(samples_[channel] + heldFrames_, input[channel], sizeof(float) * frameCount);
  }
  const bool loud = measurePeaks(input, frameCount);
  const int held = heldFrames_;
  const int finished = advance(frameCount);
  if (!loud && !needCount_ && !activeFrames_) return finished;

  for (int i = 0; i < frameCount; i++) gains_[i] = nextGain(gains_[i]);
  applyGains(held, finished);
  return finished;
}

int PeakLimiter::drain() {
  if (!ensureCapacity(holdFrames_)) return 0;
  const int held = heldFrames_;
  for (int i = 0; i < holdFrames_; i++) gains_[i] = nextGain(0);
  applyGains(held, held);
  reset();
  return held;
}

/* Moves the held frames to the front and makes room for more behind them. */
bool PeakLimiter::ensureCapacity(int frameCount) {
  for (int channel = 0; finishedFrames_ && channel < channelCount_; channel++) {
    memmove(samples_[channel], samples_[channel] + finishedFrames_, sizeof(float) * heldFrames_);
  }
  finishedFrames_ = 0;
  if (frameCount <= capacity_) return true;
  for (int channel = 0; channel < channelCount_; channel++) {
    if (!resize(&samples_[channel], holdFrames_ + frameCount)) return false;
  }
  if (!resize(&gains_, frameCount)) return false;
  capacity_ = frameCount;
  return true;
}

/* Counts the new frames in and returns how many are no longer held back. */
int PeakLimiter::advance(int frameCount) {
  const int total = heldFrames_ + frameCount;
  finishedFrames_ = total > holdFrames_ ? total - holdFrames_ : 0;
  heldFrames_ = total - finishedFrames_;
  return finishedFrames_;
}

/* Writes the loudest sample of each frame to gains_. Returns whether one exceeds full scale. */
bool PeakLimiter::measurePeaks(const float* const* input, int frameCount) {
  memset(gains_, 0, sizeof(float) * frameCount);
  float loudest = 0;
  for (int channel = 0; channel < channelCount_; channel++) {
    const float* samples = input[channel];
    for (int i = 0; i < frameCount; i++) gains_[i] = fmaxf(gains_[i], fabsf(samples[i]));
  }
  for (int i = 0; i < frameCount; i++) loudest = fmaxf(loudest, gains_[i]);
  return loudest > 1;
}

/* Applies the volumes in gains_, each found for a frame that came in holdFrames_ after its own. */
void PeakLimiter::applyGains(int heldBefore, int frameCount) {
  const float* gains = gains_ + holdFrames_ - heldBefore;
  for (int channel = 0; channel < channelCount_; channel++) {
    float* samples = samples_[channel];
    for (int i = 0; i < frameCount; i++) samples[i] *= gains[i];
  }
}

/* Takes the peak of the next frame and returns the volume of the frame holdFrames_ before it. */
float PeakLimiter::nextGain(float peak) {
  const float reduction = peak > 1 ? 1 - 1 / peak : 0;

  /* The largest reduction that any frame within the hold time needs. */
  if (needCount_ && needs_[firstNeed_].frame < frame_ - holdFrames_) {
    firstNeed_ = wrap(firstNeed_ + 1);
    needCount_--;
  }
  if (reduction > 0) {
    while (needCount_ && needs_[wrap(firstNeed_ + needCount_ - 1)].reduction <= reduction) needCount_--;
    needs_[wrap(firstNeed_ + needCount_)] = Need{frame_, reduction};
    needCount_++;
  }
  frame_++;

  released_ *= release_;
  if (needCount_ && needs_[firstNeed_].reduction > released_) released_ = needs_[firstNeed_].reduction;
  if (released_ < SMALLEST_REDUCTION) released_ = 0;

  /* Averaging over the hold time turns the step at a new peak into a straight line towards it. */
  recentSum_ += released_ - recent_[recentPosition_];
  recent_[recentPosition_] = released_;
  recentPosition_ = wrap(recentPosition_ + 1);
  if (released_ > 0) {
    activeFrames_ = holdFrames_ + 1;
  } else if (activeFrames_ && !--activeFrames_) {
    recentSum_ = 0;
  }
  return 1 - static_cast<float>(recentSum_ * share_);
}
