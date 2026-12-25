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

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import com.music.spotui.NewerAndroid;
import java.util.List;

/** Where the sound comes out: the phone's speaker, headphones, a car and so on. */
final class SoundRoute {
    /** The kinds of output. */
    static final int SPEAKER = 0;

    static final int WIRED = 1;
    static final int BLUETOOTH = 2;
    static final int USB = 3;
    static final int CAR = 4;
    static final int OTHER = 5;

    /** Names the device in the saved settings. */
    final String key;

    final String name;
    final int kind;

    SoundRoute(String key, String name, int kind) {
        this.key = key;
        this.name = name;
        this.kind = kind;
    }

    /** The output that is used now, as well as the phone says it. */
    static SoundRoute detect(Context c) {
        try {
            UiModeManager ui = c.getSystemService(UiModeManager.class);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR)
                return new SoundRoute("car", "Car (Android Auto)", CAR);
        } catch (Throwable ignored) {
        }
        try {
            AudioManager manager = c.getSystemService(AudioManager.class);
            AudioDeviceInfo device = mediaOutput(manager);
            if (device == null) device = likeliestOutput(manager);
            if (device != null)
                return of(kind(device.getType()), String.valueOf(device.getProductName()));
        } catch (Throwable ignored) {
        }
        return new SoundRoute("speaker", "Phone speaker", SPEAKER);
    }

    /** The output that Android names for music; null before Android 13. */
    private static AudioDeviceInfo mediaOutput(AudioManager manager) {
        if (Build.VERSION.SDK_INT < 33) return null;
        try {
            List<AudioDeviceInfo> outputs = NewerAndroid.mediaOutputs(manager);
            return outputs == null || outputs.isEmpty() ? null : outputs.get(0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** The connected output that Android prefers for music, by its kind. */
    private static AudioDeviceInfo likeliestOutput(AudioManager manager) {
        AudioDeviceInfo best = null;
        int highest = -1;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int rank = rank(kind(device.getType()));
            if (rank > highest) {
                highest = rank;
                best = device;
            }
        }
        return best;
    }

    static int rank(int kind) {
        return switch (kind) {
            case BLUETOOTH -> 5;
            case USB -> 4;
            case WIRED -> 3;
            case OTHER -> 1;
            default -> 0;
        };
    }

    /** The kind of a device of Android's [type], or -1 for one that plays no music. */
    static int kind(int type) {
        return switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> SPEAKER;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_LINE_ANALOG,
                    AudioDeviceInfo.TYPE_AUX_LINE -> WIRED;
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_HEARING_AID,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_BLE_BROADCAST -> BLUETOOTH;
            case AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_DOCK -> USB;
            case AudioDeviceInfo.TYPE_BUS,
                    AudioDeviceInfo.TYPE_TELEPHONY,
                    AudioDeviceInfo.TYPE_FM,
                    AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> -1;
            default -> OTHER;
        };
    }

    static SoundRoute of(int kind, String product) {
        String name = product == null ? "" : product.trim();
        return switch (kind) {
            case WIRED -> new SoundRoute("wired", "Wired headphones", WIRED);
            case BLUETOOTH ->
                    new SoundRoute("bt:" + name, orElse(name, "Bluetooth audio"), BLUETOOTH);
            case USB -> new SoundRoute("usb:" + name, orElse(name, "USB audio"), USB);
            case OTHER -> new SoundRoute("other:" + name, orElse(name, "External audio"), OTHER);
            default -> new SoundRoute("speaker", "Phone speaker", SPEAKER);
        };
    }

    private static String orElse(String name, String standard) {
        return name.isEmpty() ? standard : name;
    }
}
