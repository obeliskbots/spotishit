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

/*
 * Checks app/src/main/cpp/peak_limiter.cc on a device or an emulator (see ../README.md).
 *
 * Without arguments it checks the limiter with generated audio. With "IN.f32 OUT.s16" it runs a
 * file of 44.1 kHz stereo float samples through it, as the decoder does, for a comparison with
 * the output of Android's own decoder.
 */

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

#include <vector>

#include "../../../app/src/main/cpp/peak_limiter.h"

using Audio = std::vector<std::vector<float>>;

static const int SAMPLE_RATE = 44100;
static int failures = 0;

static void check(bool holds, const char* what) {
  printf("%s  %s\n", holds ? "ok  " : "FAIL", what);
  if (!holds) failures++;
}

/* Runs all frames through a limiter in packets of the given size. */
static Audio limit(PeakLimiter* limiter, const Audio& input, int packet) {
  const int channels = static_cast<int>(input.size()), frames = static_cast<int>(input[0].size());
  Audio result(channels);
  auto take = [&](int count) {
    for (int c = 0; c < channels; c++) result[c].insert(result[c].end(), limiter->output()[c], limiter->output()[c] + count);
  };
  for (int at = 0; at < frames; at += packet) {
    std::vector<const float*> samples;
    for (const auto& channel : input) samples.push_back(channel.data() + at);
    take(limiter->process(samples.data(), packet < frames - at ? packet : frames - at));
  }
  take(limiter->drain());
  return result;
}

static Audio limit(const Audio& input, int packet) {
  PeakLimiter* limiter = PeakLimiter::create(SAMPLE_RATE, static_cast<int>(input.size()));
  Audio result = limit(limiter, input, packet);
  PeakLimiter::destroy(limiter);
  return result;
}

static std::vector<float> tone(float volume, float frequency, int frames) {
  std::vector<float> samples(frames);
  for (int i = 0; i < frames; i++) samples[i] = volume * sinf(6.2831853f * frequency * i / SAMPLE_RATE);
  return samples;
}

static float loudest(const Audio& audio) {
  float value = 0;
  for (const auto& channel : audio) for (float sample : channel) value = fmaxf(value, fabsf(sample));
  return value;
}

static int selfCheck() {
  const int second = SAMPLE_RATE;
  const Audio quiet = { tone(0.99f, 440, second), tone(0.5f, 97, second) };
  check(limit(quiet, 1024) == quiet, "audio within full scale is unchanged");

  const Audio loud = { tone(1.9f, 440, second), tone(0.5f, 97, second) };
  const Audio limited = limit(loud, 1024);
  check(limited[0].size() == loud[0].size(), "the length stays the same");
  check(loudest(limited) <= 1.0001f, "no sample exceeds full scale");
  bool sameVolume = true;
  for (int i = 0; i < second; i++) {
    sameVolume &= fabsf(limited[0][i] * loud[1][i] - limited[1][i] * loud[0][i]) < 1e-4f;
  }
  check(sameVolume, "all channels get the same volume");
  check(limit(loud, 960) == limited && limit(loud, 100) == limited && limit(loud, 5000) == limited,
        "the packet size makes no difference");

  Audio peak = { std::vector<float>(second, 0.5f) };
  peak[0][20000] = 2;
  const std::vector<float> around = limit(peak, 1024)[0];
  const int hold = static_cast<int>(lroundf(0.015f * SAMPLE_RATE));
  check(around[20000 - hold - 1] == 0.5f, "the volume falls 15 ms before a peak at the earliest");
  check(fabsf(around[20000] - 1) < 1e-4f, "a peak ends exactly at full scale");
  float steepest = 0;
  for (int i = 1; i < second; i++) if (i != 20000 && i != 20001) steepest = fmaxf(steepest, fabsf(around[i] - around[i - 1]));
  check(steepest < 0.001f, "the volume has no steps");
  check(around[20000 + SAMPLE_RATE / 2] == 0.5f, "the volume returns to normal");

  for (int frames : { 1, 300, hold, hold + 1 }) {
    check(limit({ std::vector<float>(frames, 1.5f) }, 1024)[0].size() == static_cast<size_t>(frames), "a very short stream keeps its length");
  }

  PeakLimiter* limiter = PeakLimiter::create(SAMPLE_RATE, 2);
  limit(limiter, loud, 1024);
  const float* start[] = { loud[0].data(), loud[1].data() };
  limiter->process(start, 1024);
  limiter->reset();
  check(limit(limiter, quiet, 1024) == quiet, "nothing remains after a reset");
  PeakLimiter::destroy(limiter);
  check(!PeakLimiter::create(SAMPLE_RATE, 9) && !PeakLimiter::create(0, 2), "unsupported formats are refused");
  return failures ? 1 : 0;
}

int main(int count, char** arguments) {
  if (count != 3) return selfCheck();
  FILE* in = fopen(arguments[1], "rb");
  FILE* out = fopen(arguments[2], "wb");
  if (!in || !out) return 2;
  Audio audio(2);
  for (float frame[2]; fread(frame, sizeof(frame), 1, in) == 1;) for (int c = 0; c < 2; c++) audio[c].push_back(frame[c]);
  const clock_t start = clock();
  const Audio limited = limit(audio, 1024);
  const double used = static_cast<double>(clock() - start) / CLOCKS_PER_SEC;
  for (size_t i = 0; i < limited[0].size(); i++) for (int c = 0; c < 2; c++) {
    const long value = lroundf(limited[c][i] * 32768);
    const short sample = static_cast<short>(value > 32767 ? 32767 : value < -32768 ? -32768 : value);
    fwrite(&sample, sizeof(sample), 1, out);
  }
  printf("%.2f ms of processor time per second of audio\n", used * 1000 * SAMPLE_RATE / audio[0].size());
  return fclose(out) + fclose(in);
}
