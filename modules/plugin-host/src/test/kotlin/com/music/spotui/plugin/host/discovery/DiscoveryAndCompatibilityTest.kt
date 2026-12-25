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
package com.music.spotui.plugin.host.discovery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.os.Build
import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.plugin.api.PluginContract
import org.junit.Assert.assertEquals
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.callback.PluginCallbackListener
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiscoveryAndCompatibilityTest {

    @Test
    fun versionCompatibilityRulesEnforced() {
        val checker = ApiCompatibilityChecker(hostApiVersion = 3, hostMinSupportedApiVersion = 2)

        assertTrue(checker.check(pluginApiVersion = 3, pluginMinHostApiVersion = 2).isCompatible)
        assertTrue(checker.check(pluginApiVersion = 2, pluginMinHostApiVersion = 1).isCompatible)
        assertTrue(checker.check(pluginApiVersion = 4, pluginMinHostApiVersion = 3).isCompatible)

        val tooOld = checker.check(pluginApiVersion = 1, pluginMinHostApiVersion = 1)
        assertFalse(tooOld.isCompatible)

        val needsNewerHost = checker.check(pluginApiVersion = 4, pluginMinHostApiVersion = 4)
        assertFalse(needsNewerHost.isCompatible)

        val invalidApi = checker.check(pluginApiVersion = 0, pluginMinHostApiVersion = 1)
        assertFalse(invalidApi.isCompatible)
    }

    @Test
    @Config(sdk = [26, 28, 34])
    fun discoversExamplePluginMetadataAndSigningDigestViaPackageManager() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)

        val pkgName = "com.music.spotui.plugin.example"
        val svcClass = "com.music.spotui.plugin.example.ExampleTonePluginService"
        val certBytes = "example-signing-cert".toByteArray()
        val expectedSha = AndroidPluginDiscoverySource.sha256Hex(certBytes)
        val appInfo = ApplicationInfo().apply {
            packageName = pkgName
            enabled = true
        }

        val pkgInfo = PackageInfo().apply {
            packageName = pkgName
            applicationInfo = appInfo
            versionName = "1.0.0"
            @Suppress("DEPRECATION")
            versionCode = 1
            if (Build.VERSION.SDK_INT >= 28) longVersionCode = 1L
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature(certBytes))
        }
        val serviceInfo = ServiceInfo().apply {
            packageName = pkgName
            name = svcClass
            applicationInfo = appInfo
            exported = true
            enabled = true
            metaData = Bundle().apply {
                putString(PluginContract.MetaData.ID, "com.music.spotui.plugin.example.tone")
                putString(PluginContract.MetaData.NAME, "Example Sine Tone")
                putString(PluginContract.MetaData.DESCRIPTION, "Serves a synthesized sine tone.")
                putString(PluginContract.MetaData.AUTHOR, "Spotishit Contributors")
                putInt(PluginContract.MetaData.API_VERSION, 1)
                putInt(PluginContract.MetaData.MIN_HOST_API_VERSION, 1)
                putString(PluginContract.MetaData.CAPABILITIES, "media_match,media_stream,settings_schema,picker_activity")
                putInt(PluginContract.MetaData.DEFAULT_PRIORITY, 75)
                putBoolean(PluginContract.MetaData.SUPPORTS_CELLULAR, false)
                putString(PluginContract.MetaData.SUPPORTED_QUALITIES, "lossless,hires")
                putString(PluginContract.MetaData.PICKER_ACTION, "$pkgName.PICK")
                putBoolean(PluginContract.MetaData.DANGEROUS_MODE, false)
            }
        }
        pkgInfo.services = arrayOf(serviceInfo)
        shadowPm.installPackage(pkgInfo)
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            Intent(PluginContract.ACTION_PLUGIN),
            ResolveInfo().apply { this.serviceInfo = serviceInfo },
        )

        val source = AndroidPluginDiscoverySource(context)
        val discovered = source.discoverInstalled()

        assertEquals(1, discovered.size)
        val plugin = discovered.first()
        assertTrue("Expected valid plugin, got errors=${plugin.validationErrors}", plugin.isValid)
        assertEquals("com.music.spotui.plugin.example.tone", plugin.pluginId)
        assertEquals("Example Sine Tone", plugin.displayName)
        assertEquals(expectedSha, plugin.signingCertSha256)
        assertTrue(plugin.hasCapability(PluginContract.Capability.CAP_MEDIA_MATCH))
        assertTrue(plugin.hasCapability(PluginContract.Capability.CAP_MEDIA_STREAM))
        assertTrue(plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA))
        assertFalse(plugin.requestsInProcessExecution)
        assertEquals(75, plugin.defaultPriority)
        assertFalse(plugin.supportsCellular)
        assertEquals(listOf("lossless", "hires"), plugin.supportedQualities)

        val changed = mutableListOf<TrackDescriptor>()
        PluginHost(context, callbackListener = object : PluginCallbackListener {
            override fun onTrackOverrideChanged(pluginId: String, track: TrackDescriptor) {
                changed += track
            }
        }).use { host ->
            host.catalog.refresh()
            val track = TrackDescriptor("song")
            assertNull(host.createPickerIntent(plugin.pluginId, track))
            host.trustStore.approvePlugin(pkgName, expectedSha, plugin.capabilities)
            val launch = checkNotNull(host.createPickerIntent(plugin.pluginId, track))
            assertEquals(pkgName, launch.getPackage())
            assertEquals("$pkgName.PICK", launch.action)
            assertEquals(track, IntentCompat.getParcelableExtra(launch, PluginContract.ExtraKeys.EXTRA_PICKER_TRACK, TrackDescriptor::class.java))

            val result = Intent().putExtra(PluginContract.ExtraKeys.EXTRA_PICKER_OVERRIDE_CHANGED, true)
                .putExtra(PluginContract.ExtraKeys.EXTRA_PICKER_PLUGIN_ID, plugin.pluginId)
            assertFalse(host.handlePickerResult(plugin.pluginId, track, Activity.RESULT_CANCELED, result))
            assertTrue(host.handlePickerResult(plugin.pluginId, track, Activity.RESULT_OK, result))
            assertEquals(listOf(track), changed)
        }
    }

    @Test
    fun rejectsDangerousPluginMissingEntryOrReason() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)

        val pkgName = "org.example.dangerous.incomplete"
        val svcClass = "$pkgName.BadService"
        val appInfo = ApplicationInfo().apply {
            packageName = pkgName
            enabled = true
        }
        val pkgInfo = PackageInfo().apply {
            packageName = pkgName
            applicationInfo = appInfo
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature("bad-cert".toByteArray()))
        }
        val serviceInfo = ServiceInfo().apply {
            packageName = pkgName
            name = svcClass
            applicationInfo = appInfo
            exported = true
            enabled = true
            metaData = Bundle().apply {
                putString(PluginContract.MetaData.ID, "org.example.bad")
                putString(PluginContract.MetaData.NAME, "Bad Dangerous")
                putInt(PluginContract.MetaData.API_VERSION, 1)
                putString(PluginContract.MetaData.CAPABILITIES, "dangerous_in_process")
                putBoolean(PluginContract.MetaData.DANGEROUS_MODE, false)
            }
        }
        pkgInfo.services = arrayOf(serviceInfo)
        shadowPm.installPackage(pkgInfo)
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            Intent(PluginContract.ACTION_PLUGIN),
            ResolveInfo().apply { this.serviceInfo = serviceInfo },
        )

        val discovered = AndroidPluginDiscoverySource(context).discoverInstalled()
        assertEquals(1, discovered.size)
        val plugin = discovered.first()
        assertFalse(plugin.isValid)
        assertTrue(plugin.validationErrors.any { it.contains(PluginContract.MetaData.DANGEROUS_ENTRY) })
        assertTrue(plugin.validationErrors.any { it.contains(PluginContract.MetaData.DANGEROUS_REASON) })
    }
}
