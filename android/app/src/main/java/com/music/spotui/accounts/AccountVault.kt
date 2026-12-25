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
package com.music.spotui.accounts

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the session cookies of added Spotify accounts with an AES-GCM key held in the
 * Android Keystore, so the values in shared preferences cannot be read without the device key.
 * Each value is bound to its account id and cookie name as additional authenticated data.
 */
internal object AccountVault {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "spotishit_account_pool_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    /** The Keystore can refuse for a moment, for example while the phone starts or is short of memory. */
    private val RETRY_AFTER_MS = longArrayOf(40L, 120L)

    /** Returns the key, made first when [create] is true and there is none. Replaced in tests. */
    @Volatile
    internal var keySource: (create: Boolean) -> SecretKey = ::storedKey

    @Synchronized
    private fun storedKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        // A new key cannot open what the missing one sealed, so reading never makes one.
        check(create) { "no key" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Runs [step], and again after a short wait when it fails. */
    private fun <T> patiently(step: () -> T): T {
        for (waitMs in RETRY_AFTER_MS) {
            runCatching(step).onSuccess { return it }
            Thread.sleep(waitMs)
        }
        return step()
    }

    /** Returns `iv:ciphertext` in Base64, or an empty string for an empty [value]. */
    fun encrypt(value: String, scope: String): String = if (value.isEmpty()) "" else patiently {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keySource(true))
        cipher.updateAAD(scope.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    /** Reverses [encrypt]; returns an empty string when the value cannot be opened. */
    fun decrypt(value: String, scope: String): String = open(value, scope).orEmpty()

    /** Reverses [encrypt]; null when the value cannot be opened, which can be different later. */
    fun open(value: String, scope: String): String? {
        if (value.isEmpty()) return ""
        val parts = value.split(':')
        if (parts.size != 2) return null
        return runCatching {
            patiently {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    keySource(false),
                    GCMParameterSpec(TAG_BITS, Base64.decode(parts[0], Base64.NO_WRAP)),
                )
                cipher.updateAAD(scope.toByteArray(Charsets.UTF_8))
                String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
            }
        }.getOrNull()
    }
}
