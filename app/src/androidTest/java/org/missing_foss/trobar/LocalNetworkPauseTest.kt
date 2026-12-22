// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// A background sync stopped for Android 17's local-network permission: its
// notification stays until the permission is granted, and the grant starts
// the sync it skipped, once, wherever the permission was granted.

package org.missing_foss.trobar

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LocalNetworkPauseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val started = AtomicInteger()
    private val realStart = LocalNetworkPause.startSync

    @Before
    fun setUp() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        LocalNetworkPause.startSync = { started.incrementAndGet() }
        Prefs.setLocalNetworkPaused(context, false)
        SyncWorker.cancelLocalNetworkNotice(context)
    }

    @After
    fun tearDown() = runBlocking {
        LocalNetworkPause.startSync = realStart
        Prefs.setLocalNetworkPaused(context, false)
        SyncWorker.cancelLocalNetworkNotice(context)
    }

    private fun notice(): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.notification.channelId == "sync_attention" }?.notification

    /** Posting and cancelling reach the system's list a moment later. */
    private fun noticeSettles(present: Boolean): Notification? {
        val until = System.currentTimeMillis() + 5_000
        while ((notice() != null) != present && System.currentTimeMillis() < until) Thread.sleep(50)
        return notice()
    }

    /** What a background run does when it stops for the permission. */
    private suspend fun pause() {
        Prefs.setLocalNetworkPaused(context, true)
        SyncWorker.notifyLocalNetworkNeeded(context)
        noticeSettles(present = true)
    }

    @Test
    fun theNoticeIsNotClearedByItsTap() = runBlocking {
        pause()
        val posted = notice() ?: error("not posted")
        assertEquals("no auto-cancel", 0, posted.flags and Notification.FLAG_AUTO_CANCEL)
        assertNotNull("a tap opens the app", posted.contentIntent)
    }

    @Test
    fun allowedThePausedSyncStartsAndTheNoticeGoes() = runBlocking {
        pause()
        assertTrue(LocalNetworkPause.resumeIfAllowed(context) { true })
        assertEquals(1, started.get())
        assertFalse(Prefs.localNetworkPaused(context))
        assertEquals("the notice is gone", null, noticeSettles(present = false))
    }

    @Test
    fun stillRefusedNothingStartsAndTheNoticeStays() = runBlocking {
        pause()
        assertFalse(LocalNetworkPause.resumeIfAllowed(context) { false })
        assertEquals(0, started.get())
        assertTrue(Prefs.localNetworkPaused(context))
        assertNotNull("the notice stays", notice())
    }

    @Test
    fun withNothingPausedAResumeStartsNothing() = runBlocking {
        assertFalse(LocalNetworkPause.resumeIfAllowed(context) { true })
        assertEquals(0, started.get())
    }

    @Test
    fun unpairingClearsThePauseAndItsNotice() = runBlocking {
        pause()
        SyncWorker.unpair(context)
        assertFalse(Prefs.localNetworkPaused(context))
        assertEquals("the notice is gone", null, noticeSettles(present = false))
        assertFalse(LocalNetworkPause.resumeIfAllowed(context) { true })
        assertEquals(0, started.get())
    }

    @Test
    fun theBannersGrantAndTheResumeAfterItStartOneSync() = runBlocking {
        pause()
        listOf(
            async { LocalNetworkPause.afterGrant(context) },
            async { LocalNetworkPause.resumeIfAllowed(context) { true } },
        ).awaitAll()
        assertEquals(1, started.get())
    }
}
