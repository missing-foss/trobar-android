// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// A manual sync still waiting when the Sync via setting changes takes the
// new setting: before, it kept the network it was enqueued with and went on
// waiting for Wi-Fi after the switch to Wi-Fi + mobile.

package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SyncSettingChangeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val work = WorkManager.getInstance(context)
    private lateinit var modeBefore: String

    @Before
    fun setUp(): Unit = runBlocking {
        modeBefore = Prefs.networkMode(context).first()
        // Not paired: a manual sync the update lets start fails at once,
        // instead of syncing anything.
        Prefs.clearPairing(context)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        work.cancelUniqueWork(SyncWorker.MANUAL_WORK_NAME).result.get()
        Prefs.setNetworkMode(context, modeBefore)
        SyncWorker.schedulePeriodic(context)
    }

    /** A manual sync enqueued under Wi-Fi only, held by a delay so that it
     * is still waiting when the setting changes. */
    private fun enqueueWaitingWifiOnly(): UUID {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setInitialDelay(1, TimeUnit.HOURS)
            .build()
        work.enqueueUniqueWork(SyncWorker.MANUAL_WORK_NAME, ExistingWorkPolicy.REPLACE, request).result.get()
        return request.id
    }

    private fun info(id: UUID): WorkInfo = work.getWorkInfoById(id).get()!!

    @Test
    fun aWaitingManualSyncTakesTheNewSetting(): Unit = runBlocking {
        val id = enqueueWaitingWifiOnly()
        assertEquals(WorkInfo.State.ENQUEUED, info(id).state) // the control
        assertEquals(NetworkType.UNMETERED, info(id).constraints.requiredNetworkType)

        Prefs.setNetworkMode(context, Prefs.NETWORK_WIFI_AND_MOBILE)
        SyncWorker.networkSettingChanged(context)

        // The same work, not a second one, now asks for what the setting says.
        assertEquals(NetworkType.NOT_ROAMING, info(id).constraints.requiredNetworkType)
        assertEquals(listOf(id), work.getWorkInfosForUniqueWork(SyncWorker.MANUAL_WORK_NAME).get().map { it.id })
    }

    @Test
    fun aFinishedManualSyncStaysFinished(): Unit = runBlocking {
        val id = enqueueWaitingWifiOnly()
        work.cancelWorkById(id).result.get()
        assertEquals(WorkInfo.State.CANCELLED, info(id).state)

        Prefs.setNetworkMode(context, Prefs.NETWORK_WIFI_AND_MOBILE)
        SyncWorker.networkSettingChanged(context)

        // Nothing started again, nothing rewritten.
        assertEquals(WorkInfo.State.CANCELLED, info(id).state)
        assertEquals(NetworkType.UNMETERED, info(id).constraints.requiredNetworkType)
        assertEquals(listOf(id), work.getWorkInfosForUniqueWork(SyncWorker.MANUAL_WORK_NAME).get().map { it.id })
    }
}
