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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** What the sound processor does with samples that are no numbers, as a damaged file can hold. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class SoundProcessorInputTest {
    private static final int RATE = 44100;
    private static final int FRAMES = 4410;

    /** A tone in stereo, in which [broken] stands in place of one sample unless it is 0. */
    private static ByteBuffer tone(float broken) {
        ByteBuffer sound = ByteBuffer.allocateDirect(FRAMES * 2 * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < FRAMES; i++) {
            float value = (float) (0.3 * Math.sin(2 * Math.PI * 440 * i / RATE));
            sound.putFloat(i == 100 && broken != 0 ? broken : value);
            sound.putFloat(value);
        }
        sound.flip();
        return sound;
    }

    private static float loudest(ByteBuffer output) {
        output.order(ByteOrder.nativeOrder());
        float loudest = 0;
        while (output.remaining() >= 4) {
            float sample = output.getFloat();
            assertTrue("sample " + sample, Float.isFinite(sample));
            loudest = Math.max(loudest, Math.abs(sample));
        }
        return loudest;
    }

    private static void playsOnAfter(float broken) throws Exception {
        SoundProcessor processor = new SoundProcessor();
        processor.configure(new AudioFormat(RATE, 2, C.ENCODING_PCM_FLOAT));
        processor.flush();
        float[] bands = {4, 3, 2, 0, -2, 0, 2, 3, 4, 2};
        processor.config(new SoundConfig(true, bands, 0, 6, false, 0, 0, -14));
        // The first scene has reverb, which plays its own output again.
        processor.fx(new SoundEffect(SoundScenes.VALUES[0]));
        processor.queueInput(tone(broken));
        loudest(processor.getOutput());
        processor.queueInput(tone(0));
        assertTrue(loudest(processor.getOutput()) > 0.05f);
    }

    @Test
    public void oneBrokenSampleDoesNotSilenceTheRest() throws Exception {
        SoundFx.init(RuntimeEnvironment.getApplication());
        playsOnAfter(Float.NaN);
        playsOnAfter(Float.POSITIVE_INFINITY);
        playsOnAfter(Float.NEGATIVE_INFINITY);
    }

    @Test
    public void everyNumberIsPlayedAsItIs() throws Exception {
        SoundFx.init(RuntimeEnvironment.getApplication());
        SoundProcessor processor = new SoundProcessor();
        processor.configure(new AudioFormat(RATE, 1, C.ENCODING_PCM_FLOAT));
        processor.flush();
        // Its own settings: those of the whole app can be left over from another test.
        processor.config(
                new SoundConfig(false, new float[EqualizerPresets.BANDS.length], 0, 0, false, 0, 0, -14));
        processor.fx(SoundEffect.OFF);
        float[] samples = {0f, -0f, 1f, -1f, 1.5f, Float.MIN_VALUE, 1e30f};
        ByteBuffer input = ByteBuffer.allocateDirect(4 * samples.length).order(ByteOrder.nativeOrder());
        for (float sample : samples) {
            input.putFloat(sample);
        }
        input.flip();
        processor.queueInput(input);
        ByteBuffer output = processor.getOutput().order(ByteOrder.nativeOrder());
        for (float sample : samples) {
            assertEquals(sample, output.getFloat(), 0f);
        }
    }
}
