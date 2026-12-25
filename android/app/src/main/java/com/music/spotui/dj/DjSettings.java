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

package com.music.spotui.dj;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class DjSettings {
    static final String DEFAULT_BASE = "https://api.groq.com/openai/v1";
    static final String DEFAULT_MODEL = "llama-3.3-70b-versatile";
    private static final String PREFS = "spotishit_dj";
    private static final String ALIAS = "spotishit_dj_key";

    static final int TALK_OFF = 0;
    static final int TALK_SOMETIMES = 1;
    static final int TALK_EVERY = 2;

    private final SharedPreferences prefs;

    DjSettings(Context context) {
        prefs = context.getSharedPreferences(PREFS, 0);
    }

    String base() {
        String v = prefs.getString("base", DEFAULT_BASE);
        return v == null || v.trim().length() == 0 ? DEFAULT_BASE : v.trim();
    }

    String model() {
        String v = prefs.getString("model", DEFAULT_MODEL);
        return v == null || v.trim().length() == 0 ? DEFAULT_MODEL : v.trim();
    }

    String fastModel() {
        String v = prefs.getString("fastModel", "");
        if (v == null || v.trim().length() == 0) {
            return model();
        }
        return v.trim();
    }

    boolean breakMode() {
        return prefs.getBoolean("breakMode", false);
    }

    String prefsFast() {
        String v = prefs.getString("fastModel", "");
        return v == null ? "" : v;
    }

    int talk() {
        return prefs.getInt("talk", TALK_EVERY);
    }

    boolean voice() {
        return prefs.getBoolean("voice", true);
    }

    /** The on-device Supertonic voice when its pack is installed, else the phone voice. */
    static final int ENGINE_ON_DEVICE = 0;
    /** The phone's installed text-to-speech engine. */
    static final int ENGINE_PHONE = 1;
    /** The online Gemini text-to-speech voice, used with the listener's own Gemini API key. */
    static final int ENGINE_ONLINE = 2;

    /** The Gemini speech model used for the online voice when none was chosen. */
    static final String DEFAULT_TTS_MODEL = "gemini-3.8-flash-tts";
    /** The faster, lighter Gemini speech model. */
    static final String LITE_TTS_MODEL = "gemini-3.8-flash-lite-tts";
    /** The Gemini voice used when none was chosen. */
    static final String DEFAULT_TTS_VOICE = "Puck";

    int voiceEngine() {
        int v = prefs.getInt("voiceEngine", ENGINE_ON_DEVICE);
        return v == ENGINE_PHONE || v == ENGINE_ONLINE ? v : ENGINE_ON_DEVICE;
    }

    /** The prebuilt Gemini voice for the online voice, such as {@code Puck}. */
    String ttsVoice() {
        String v = prefs.getString("ttsVoice", "");
        return v == null || v.trim().length() == 0 ? DEFAULT_TTS_VOICE : v.trim();
    }

    /** The Gemini speech model for the online voice. */
    String ttsModel() {
        String v = prefs.getString("ttsModel", "");
        return v == null || v.trim().length() == 0 ? DEFAULT_TTS_MODEL : v.trim();
    }

    /** True when the listener picked the AI models by hand; discovery then leaves them alone. */
    boolean modelsPinned() {
        return prefs.getBoolean("modelsPinned", false);
    }

    int localVoice() {
        return Math.max(0, Math.min(DjOfflineVoice.NAMES.length - 1, prefs.getInt("localVoice", 0)));
    }

    String phoneVoice() {
        return prefs.getString("phoneVoice", "");
    }

    float speechRate() {
        return prefs.getFloat("rate", 1.05f);
    }

    boolean explicitOk() {
        return prefs.getBoolean("explicit", true);
    }

    boolean aiCurate() {
        return prefs.getBoolean("aiCurate", true);
    }

    /** What the DJ calls the listener; empty to use the first name of the signed-in profile. */
    String nickname() {
        String v = prefs.getString("nickname", "");
        return v == null ? "" : v.trim();
    }

    String moodLine() {
        return prefs.getString("mood", "");
    }

    void put(String key, Object value) {
        SharedPreferences.Editor e = prefs.edit();
        if (value instanceof Boolean) {
            e.putBoolean(key, (Boolean) value);
        } else if (value instanceof Integer) {
            e.putInt(key, (Integer) value);
        } else if (value instanceof Float) {
            e.putFloat(key, (Float) value);
        } else if (value == null) {
            e.remove(key);
        } else {
            e.putString(key, String.valueOf(value));
        }
        e.apply();
    }

    /** The value stored under [name], or null when the listener never chose one. */
    Object chosen(String name) {
        return prefs.getAll().get(name);
    }

    boolean hasKey() {
        return prefs.contains("key");
    }

    String key() {
        return secretGet("key");
    }

    boolean setKey(String value) {
        return secretSet("key", value);
    }

    boolean hasTtsKey() {
        return prefs.contains("geminiKey");
    }

    /** The Gemini API key for the online voice, or an empty string. */
    String ttsKey() {
        return secretGet("geminiKey");
    }

    boolean setTtsKey(String value) {
        return secretSet("geminiKey", value);
    }

    /** Reads a value sealed with the Android Keystore key under the preference [name]. */
    private String secretGet(String name) {
        String stored = prefs.getString(name, null);
        if (stored == null) {
            return "";
        }
        try {
            byte[] all = Base64.decode(stored, Base64.NO_WRAP);
            byte[] iv = new byte[12];
            System.arraycopy(all, 0, iv, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, iv));
            cipher.updateAAD(PREFS.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(all, 12, all.length - 12);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Throwable error) {
            return "";
        }
    }

    /** Seals [value] with the Android Keystore key and stores it under [name]; blank removes it. */
    private boolean secretSet(String name, String value) {
        if (value == null || value.trim().length() == 0) {
            put(name, null);
            return true;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secret());
            cipher.updateAAD(PREFS.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            byte[] sealed = cipher.doFinal(value.trim().getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(sealed, 0, all, iv.length, sealed.length);
            put(name, Base64.encodeToString(all, Base64.NO_WRAP));
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    private static SecretKey secret() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        KeyStore.Entry entry = store.getEntry(ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
