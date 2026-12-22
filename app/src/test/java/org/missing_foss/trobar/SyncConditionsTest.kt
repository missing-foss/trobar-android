// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/** The rule behind the sentence a send to this phone shows instead of
 * starting the sync: the constraint each Sync via setting maps to in the
 * worker (Wi-Fi only is UNMETERED, not a transport), and nothing else
 * holds a manual sync. */
class SyncConditionsTest {
    @Test
    fun offlineBlocksEveryMode() {
        for (mode in listOf(Prefs.NETWORK_WIFI_ONLY, Prefs.NETWORK_WIFI_AND_MOBILE, Prefs.NETWORK_ANY)) {
            assertEquals(mode, R.string.sync_blocked_offline, SyncConditions.blockingReason(mode, online = false, unmetered = false, roaming = false))
        }
    }

    @Test
    fun wifiOnlyWaitsForAnUnmeteredNetworkWhateverTheTransport() {
        // Metered Wi-Fi (a hotspot) holds the sync; unmetered mobile does not.
        assertEquals(
            R.string.sync_blocked_needs_unmetered,
            SyncConditions.blockingReason(Prefs.NETWORK_WIFI_ONLY, online = true, unmetered = false, roaming = false),
        )
        assertNull(SyncConditions.blockingReason(Prefs.NETWORK_WIFI_ONLY, online = true, unmetered = true, roaming = false))
    }

    @Test
    fun mobileWithoutRoamingWaitsWhileRoaming() {
        assertEquals(
            R.string.sync_blocked_roaming,
            SyncConditions.blockingReason(Prefs.NETWORK_WIFI_AND_MOBILE, online = true, unmetered = false, roaming = true),
        )
        assertNull(SyncConditions.blockingReason(Prefs.NETWORK_WIFI_AND_MOBILE, online = true, unmetered = false, roaming = false))
    }

    @Test
    fun eachSettingIsReadBackFromTheConstraintItGives() {
        for (mode in listOf(Prefs.NETWORK_WIFI_ONLY, Prefs.NETWORK_WIFI_AND_MOBILE, Prefs.NETWORK_ANY)) {
            assertEquals(mode, SyncConditions.modeFor(SyncWorker.networkTypeFor(mode)))
        }
    }

    private fun manual(state: WorkInfo.State, network: NetworkType) = WorkInfo(
        UUID.randomUUID(), state, emptySet(),
        constraints = Constraints.Builder().setRequiredNetworkType(network).build(),
    )

    @Test
    fun aWaitingSyncIsCheckedAgainstItsOwnNetworkNotTheSetting() {
        // Enqueued under Wi-Fi only: whatever the setting says now, the
        // reason is the one for Wi-Fi only.
        val asked = mutableListOf<String>()
        val reason = SyncConditions.waitingReason(manual(WorkInfo.State.ENQUEUED, NetworkType.UNMETERED)) { mode ->
            asked += mode
            R.string.sync_blocked_needs_unmetered.takeIf { mode == Prefs.NETWORK_WIFI_ONLY }
        }
        assertEquals(R.string.sync_blocked_needs_unmetered, reason)
        assertEquals(listOf(Prefs.NETWORK_WIFI_ONLY), asked)
    }

    @Test
    fun onlyAWaitingSyncHasAReason() {
        for (state in WorkInfo.State.entries - WorkInfo.State.ENQUEUED) {
            assertNull(state.name, SyncConditions.waitingReason(manual(state, NetworkType.UNMETERED)) { R.string.sync_blocked_offline })
        }
        assertNull(SyncConditions.waitingReason(null) { R.string.sync_blocked_offline })
    }

    @Test
    fun anyNetworkRunsWheneverOnline() {
        assertNull(SyncConditions.blockingReason(Prefs.NETWORK_ANY, online = true, unmetered = false, roaming = true))
    }
}
