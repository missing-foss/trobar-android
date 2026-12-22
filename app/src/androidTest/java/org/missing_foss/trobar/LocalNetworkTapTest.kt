// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The "Sync paused" notification's tap, once Android no longer shows the
// local-network dialog: Android refuses at once, so the tap opens Trobar's
// page in Android's settings, where the permission can still be allowed.

package org.missing_foss.trobar

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalNetworkTapTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val realStart = LocalNetworkPause.startSync
    // Blocking: the settings page is recorded, never really opened.
    private val settings = Instrumentation.ActivityMonitor(
        IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { addDataScheme("package") },
        Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true,
    )
    private val opened = Instrumentation.ActivityMonitor(MainActivity::class.java.name, null, false)

    private fun shell(vararg args: String) {
        instrumentation.uiAutomation.executeShellCommand(args.joinToString(" ")).close()
    }

    @Before
    fun setUp() = runBlocking {
        // The permission only exists on Android 17.
        assumeTrue(LocalNetwork.applies())
        instrumentation.uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LocalNetworkPause.startSync = { }
        // Not granted, and fixed: what two refusals leave, with no revoke
        // (a revoke would kill this process).
        shell("pm", "set-permission-flags", context.packageName, LocalNetwork.PERMISSION, "user-fixed")
        instrumentation.addMonitor(settings)
        instrumentation.addMonitor(opened)
        Prefs.setLocalNetworkPaused(context, true)
        SyncWorker.notifyLocalNetworkNeeded(context)
    }

    @After
    fun tearDown() = runBlocking {
        if (!LocalNetwork.applies()) return@runBlocking
        instrumentation.removeMonitor(settings)
        instrumentation.removeMonitor(opened)
        opened.lastActivity?.finish()
        shell("pm", "clear-permission-flags", context.packageName, LocalNetwork.PERMISSION, "user-fixed")
        LocalNetworkPause.startSync = realStart
        Prefs.setLocalNetworkPaused(context, false)
        SyncWorker.cancelLocalNetworkNotice(context)
    }

    @Test
    fun onceAndroidStopsAskingTheTapOpensTrobarsPageInSettings() {
        val until = System.currentTimeMillis() + 5_000
        var tap = null as android.app.PendingIntent?
        while (tap == null && System.currentTimeMillis() < until) {
            tap = context.getSystemService(NotificationManager::class.java).activeNotifications
                .firstOrNull { it.notification.channelId == "sync_attention" }?.notification?.contentIntent
            if (tap == null) Thread.sleep(50)
        }
        assertNotNull("the notice is posted", tap)
        tap!!.send()
        assertNotNull("the tap opens the app", opened.waitForActivityWithTimeout(10_000))
        val deadline = System.currentTimeMillis() + 10_000
        while (settings.hits == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals("Trobar's page in Android's settings is opened once", 1, settings.hits)
    }
}
