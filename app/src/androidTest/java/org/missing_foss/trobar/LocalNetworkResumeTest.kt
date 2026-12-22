// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The app coming to the front is where a grant made elsewhere, in Android's
// settings or the dialog, starts the sync the pause skipped. Below Android 17
// the permission doesn't apply, so it counts as granted.

package org.missing_foss.trobar

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LocalNetworkResumeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val started = AtomicInteger()
    private val realStart = LocalNetworkPause.startSync

    @Before
    fun setUp() = runBlocking {
        assumeTrue("the permission counts as granted here", LocalNetwork.granted(context))
        LocalNetworkPause.startSync = { started.incrementAndGet() }
        Prefs.setLocalNetworkPaused(context, false)
    }

    @After
    fun tearDown() = runBlocking {
        LocalNetworkPause.startSync = realStart
        Prefs.setLocalNetworkPaused(context, false)
        SyncWorker.cancelLocalNetworkNotice(context)
    }

    /** The start runs on the activity's scope, a moment after resuming. */
    private fun startsSettle(expected: Int): Int {
        val until = System.currentTimeMillis() + 5_000
        while (started.get() < expected && System.currentTimeMillis() < until) Thread.sleep(50)
        Thread.sleep(300) // and no second one comes
        return started.get()
    }

    @Test
    fun openingTheAppWithASyncPausedStartsItOnce() = runBlocking {
        Prefs.setLocalNetworkPaused(context, true)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertEquals(1, startsSettle(1))
            assertFalse("the pause is cleared", Prefs.localNetworkPaused(context))
        }
    }

    @Test
    fun comingBackAfterAllowingElsewhereStartsThePausedSync() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals("nothing paused, nothing started", 0, startsSettle(0))
            // Away in Android's settings: a background run paused meanwhile.
            scenario.moveToState(Lifecycle.State.CREATED)
            Prefs.setLocalNetworkPaused(context, true)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(1, startsSettle(1))
            assertFalse("the pause is cleared", Prefs.localNetworkPaused(context))
        }
    }
}
