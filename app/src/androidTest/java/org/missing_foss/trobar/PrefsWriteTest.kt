// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DataStore runs a write's transform in the caller's coroutine context, while
 * holding the store's write lock. A caller whose dispatcher stops running
 * (a test's dispatcher once the test is over, in the UI tests) would hold
 * that lock for good, and every later write in the process would wait for
 * ever. Prefs' writes run on Dispatchers.IO, so no caller's dispatcher can.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PrefsWriteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun reset() {
        runBlocking { withTimeout(10_000) { Prefs.setAppModeChoice(context, AppModeChoice.AUTO) } }
    }

    @Test
    fun aWriteFromADispatcherThatStopsRunningDoesNotBlockTheNextWrite() = runBlocking {
        val stalled = StandardTestDispatcher()
        val scope = CoroutineScope(stalled)
        // Started, then never run again: the dispatcher is advanced exactly once.
        scope.launch { Prefs.setAppModeChoice(context, AppModeChoice.FULL) }
        stalled.scheduler.runCurrent()
        try {
            withContext(Dispatchers.IO) {
                withTimeout(10_000) { Prefs.setAppModeChoice(context, AppModeChoice.SIMPLE) }
            }
            assertEquals(AppModeChoice.SIMPLE, Prefs.appModeChoice(context).first())
        } finally {
            // Let the stalled write finish (or see its cancellation), so the store is free again.
            scope.cancel()
            stalled.scheduler.advanceUntilIdle()
        }
    }
}
