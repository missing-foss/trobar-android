// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// Where a sync stands, read from the manual and the scheduled work and the
// stored last error; and the line every tab shows for it, including the
// "just finished" that follows a run and then goes; and the brand mark beside
// that line and on the status card, in the state the sync is in. The
// indicator is one clickable node, so its mark is found in the unmerged tree;
// the absence checks look there too, or they could not fail.

package org.missing_foss.trobar

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertTextEquals
import kotlinx.coroutines.runBlocking
import androidx.compose.foundation.layout.Column
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.workDataOf
import java.util.Locale
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncStatusTest {
    @get:Rule
    val compose = composeRule()

    @Test
    fun aRunCheckingThePhonesFilesSaysSoNotSyncInProgress() {
        val running = WorkInfo(UUID.randomUUID(), WorkInfo.State.RUNNING, emptySet(), workDataOf(),
            workDataOf(SyncWorker.KEY_DONE to 0, SyncWorker.KEY_TOTAL to 0, SyncWorker.KEY_CHECKING to true))
        val status = syncStatusOf(running, null, null, null)
        assertEquals(true, status.checking)
        compose.setContent { MaterialTheme { SyncIndicator(status, ConnState.OK) {} } }
        compose.onNodeWithText("Checking the files on this phone…").assertExists()
        compose.onAllNodesWithText("Sync in progress", substring = true).assertCountEquals(0)
    }

    @Test
    fun inSettingsWithTheServerUnreachableACheckSaysSoOnTheCard() {
        settingsTabWithIndicator(SyncStatus(SyncPhase.RUNNING, checking = true), ConnState.UNREACHABLE)
        compose.onAllNodesWithText("Checking the files on this phone…", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("Sync in progress", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    private fun work(state: WorkInfo.State, progress: Pair<Int, Int>? = null, error: String? = null) = WorkInfo(
        UUID.randomUUID(), state, emptySet(),
        workDataOf(SyncWorker.KEY_DOWNLOADED to 3, SyncWorker.KEY_DELETED to 1, SyncWorker.KEY_FAILED to 0, SyncWorker.KEY_ERROR to error),
        progress?.let { (d, t) -> workDataOf(SyncWorker.KEY_DONE to d, SyncWorker.KEY_TOTAL to t) } ?: workDataOf(),
    )

    @Test
    fun aSyncNowThatStoppedToAskIsIdleWithNoResult() {
        val asked = WorkInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, emptySet(), workDataOf(SyncWorker.KEY_WAITS_FOR_ANSWER to 7))
        val s = syncStatusOf(asked, null, null, null)
        assertEquals(SyncPhase.IDLE, s.phase)
        assertEquals(null, s.result)
    }

    @Test
    fun theScheduledWorkBetweenRunsIsNotASync() {
        // ENQUEUED is where a periodic work sits between runs: not waiting, idle.
        assertEquals(SyncPhase.IDLE, syncStatusOf(null, work(WorkInfo.State.ENQUEUED), null, null).phase)
    }

    @Test
    fun aRunningScheduledSyncIsShownWithItsProgress() {
        val s = syncStatusOf(null, work(WorkInfo.State.RUNNING, progress = 4 to 10), null, null)
        assertEquals(SyncPhase.RUNNING, s.phase)
        assertEquals(4, s.done)
        assertEquals(10, s.total)
    }

    @Test
    fun aManualSyncHeldByItsConstraintsIsWaitingWithTheReason() {
        val s = syncStatusOf(work(WorkInfo.State.ENQUEUED), work(WorkInfo.State.ENQUEUED), null, R.string.sync_blocked_needs_unmetered)
        assertEquals(SyncPhase.WAITING, s.phase)
        assertEquals(R.string.sync_blocked_needs_unmetered, s.waitingReason)
    }

    @Test
    fun aFailureFromEitherSourceIsAFailure() {
        assertEquals("boom", syncStatusOf(work(WorkInfo.State.FAILED, error = "boom"), null, null, null).error)
        // The scheduled work leaves no FAILED record; its error is the stored one.
        val stored = syncStatusOf(null, work(WorkInfo.State.ENQUEUED), "stored", null)
        assertEquals(SyncPhase.FAILED, stored.phase)
        assertEquals("stored", stored.error)
    }

    @Test
    fun aSucceededManualSyncCarriesItsCounts() {
        val s = syncStatusOf(work(WorkInfo.State.SUCCEEDED), null, null, null)
        assertEquals(SyncPhase.SUCCEEDED, s.phase)
        assertEquals(3, s.result?.downloaded)
        assertNull(s.error)
    }

    @Test
    fun theIndicatorSaysNothingWhenThereIsNothingToSay() {
        var status by mutableStateOf(SyncStatus(SyncPhase.IDLE))
        compose.setContent { MaterialTheme { SyncIndicator(status, ConnState.OK) {} } }
        compose.onAllNodesWithTag("sync_indicator").assertCountEquals(0)
        // An old SUCCEEDED record is not news either: nothing ran while this was on screen.
        status = SyncStatus(SyncPhase.SUCCEEDED, result = WorkSyncResult(3, 1, 0, null))
        compose.onAllNodesWithTag("sync_indicator").assertCountEquals(0)
    }

    @Test
    fun theIndicatorShowsProgressThenTheFinishThenGoes() {
        var status by mutableStateOf(SyncStatus(SyncPhase.RUNNING, done = 4, total = 10))
        var opened = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { SyncIndicator(status, ConnState.OK) { opened++ } } }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sync in progress… 4 / 10").assertExists()
        compose.onNodeWithTag(syncMarkTag(MarkState.SYNCING), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("sync_indicator").performClick()
        assertEquals(1, opened)

        status = SyncStatus(SyncPhase.SUCCEEDED, result = WorkSyncResult(3, 1, 0, null))
        compose.mainClock.advanceTimeBy(FRAME_MS)
        compose.onNodeWithText("Sync finished", substring = true).assertExists()
        compose.onNodeWithTag(syncMarkTag(MarkState.SUCCESS), useUnmergedTree = true).assertExists()
        compose.mainClock.advanceTimeBy(FINISH_GONE_MS)
        compose.onAllNodesWithTag("sync_indicator").assertCountEquals(0)
    }

    @Test
    fun theIndicatorSaysWhyASyncIsWaitingAndWhenTheServerRefuses() {
        var conn by mutableStateOf(ConnState.OK)
        compose.setContent {
            MaterialTheme { SyncIndicator(SyncStatus(SyncPhase.WAITING, waitingReason = R.string.sync_blocked_offline), conn) {} }
        }
        compose.onNodeWithText(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.sync_blocked_offline)).assertExists()
        compose.onNodeWithTag(syncMarkTag(MarkState.IDLE), useUnmergedTree = true).assertExists()
        conn = ConnState.UNAUTHORIZED
        compose.onNodeWithText("The server no longer accepts this phone", substring = true).assertExists()
        compose.onNodeWithTag(syncMarkTag(MarkState.ERROR), useUnmergedTree = true).assertExists()
    }

    @Test
    fun aFailedSyncShowsTheErrorMarkInTheIndicator() {
        compose.setContent { MaterialTheme { SyncIndicator(SyncStatus(SyncPhase.FAILED, error = "boom"), ConnState.OK) {} } }
        compose.onNodeWithText("The last sync failed", substring = true).assertExists()
        compose.onNodeWithTag(syncMarkTag(MarkState.ERROR), useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag(syncMarkTag(MarkState.SUCCESS), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aSyncStoppedForTheLocalNetworkPermissionSaysSoInASentence() {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        val status = syncStatusOf(work(WorkInfo.State.FAILED, error = SyncWorker.ERROR_LOCAL_NETWORK), null, null, null)
        compose.setContent { MaterialTheme { SyncStatusCard(pairing, status) } }
        compose.waitForText("Sync paused: Trobar needs local network access. Details in Settings.")
        compose.onAllNodesWithText(SyncWorker.ERROR_LOCAL_NETWORK, substring = true).assertCountEquals(0)
    }

    @Test
    fun aWaitingSyncLeavesSyncNowOpenOnTheCard() {
        // Sync now enqueues the waiting sync again under the current setting.
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        compose.setContent {
            MaterialTheme { SyncStatusCard(pairing, SyncStatus(SyncPhase.WAITING, waitingReason = R.string.sync_blocked_needs_unmetered)) }
        }
        compose.onNodeWithTag("sync_now").assertIsEnabled()
    }

    @Test
    fun anOtherSyncErrorIsStillShownAfterFailed() {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        compose.setContent { MaterialTheme { SyncStatusCard(pairing, SyncStatus(SyncPhase.FAILED, error = "boom")) } }
        compose.waitForText("Failed: boom")
    }

    /** Tracks deleted from the phone wait for the question (Sync now's
     * screen, or the notification): neither card shows a notice for them. */
    @Test
    fun tracksWaitingForAnAnswerHaveNoNoticeOnEitherCard() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        val missing = """[{"track_id":7,"relative_path":"Aphelion/Parallax/01 One.flac"}]"""
        runBlocking { Prefs.setPendingMissingTracks(context, missing) }
        var full by mutableStateOf(false)
        try {
            compose.setContent { MaterialTheme { SyncStatusCard(pairing, SyncStatus(SyncPhase.IDLE), full = full) } }
            for (layout in listOf(false, true)) {
                full = layout
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("sync_now").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                compose.onAllNodesWithText("Show which").assertCountEquals(0)
                compose.onAllNodesWithText("Aphelion", substring = true).assertCountEquals(0)
            }
        } finally {
            runBlocking { Prefs.setPendingMissingTracks(context, null) }
        }
    }

    /** A sync started from Settings asks there about the tracks no longer on
     * the server, in the full layout too: its basket isn't on this screen.
     * Old copies stay the basket's to ask about in that layout. */
    @Test
    fun tracksNoLongerOnTheServerAskOnEitherCard() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        val gone = """[{"track_id":7,"relative_path":"Aphelion/Parallax/01 One.flac","copy":true}]"""
        var full by mutableStateOf(true)
        var phase by mutableStateOf(SyncPhase.IDLE)
        try {
            compose.setContent { MaterialTheme { SyncStatusCard(pairing, SyncStatus(phase), full = full) } }
            compose.waitForIdle()
            compose.onAllNodesWithTag("gone_notice").assertCountEquals(0)
            // As the end of a sync stores it, with the screen open.
            runBlocking { Prefs.setPendingGoneTracks(context, gone) }
            for (layout in listOf(true, false)) {
                full = layout
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("gone_notice").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("gone_notice").assertTextEquals("1 track is no longer on the server")
                compose.onNodeWithTag("gone_keep").assertIsEnabled()
                compose.onNodeWithTag("gone_delete").assertIsEnabled()
            }
            full = true
            phase = SyncPhase.RUNNING
            compose.waitForIdle()
            compose.onNodeWithTag("gone_keep").assertIsNotEnabled()
        } finally {
            runBlocking { Prefs.setPendingGoneTracks(context, null) }
        }
    }

    @Test
    fun inFrenchTheResultHasTheSpaceBeforeItsColon() {
        val result = WorkSyncResult(0, 0, 0, null)
        compose.setContent {
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).apply { setLocale(Locale.FRENCH) }
            CompositionLocalProvider(LocalContext provides base.createConfigurationContext(config), LocalConfiguration provides config) {
                MaterialTheme { Text(finishedSummary(result), Modifier.testTag("summary")) }
            }
        }
        compose.onNodeWithTag("summary").assertTextEquals("Synchronisation terminée : 0 téléchargé, 0 supprimé")
    }

    @Test
    fun theResultSaysHowManyAreStillMissing() {
        var result by mutableStateOf(WorkSyncResult(0, 0, 0, null, stillMissing = 11))
        compose.setContent { MaterialTheme { Text(finishedSummary(result), Modifier.testTag("summary")) } }
        compose.onNodeWithTag("summary").assertTextEquals(
            "Sync finished: 0 downloaded, 0 deleted. 11 tracks are still missing: they could not be downloaded again")
        result = WorkSyncResult(3, 1, 0, null)
        compose.onNodeWithTag("summary").assertTextEquals("Sync finished: 3 downloaded, 1 deleted")
    }

    @Test
    fun theStatusCardShowsTheMarkForEachPhase() {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        var status by mutableStateOf(SyncStatus(SyncPhase.IDLE))
        // A running sync turns the star for ever: drive the clock by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { SyncStatusCard(pairing, status) } }
        val expected = listOf(
            SyncStatus(SyncPhase.IDLE) to MarkState.IDLE,
            SyncStatus(SyncPhase.WAITING) to MarkState.IDLE,
            SyncStatus(SyncPhase.RUNNING, done = 1, total = 2) to MarkState.SYNCING,
            SyncStatus(SyncPhase.SUCCEEDED, result = WorkSyncResult(3, 1, 0, null)) to MarkState.SUCCESS,
            SyncStatus(SyncPhase.FAILED, error = "boom") to MarkState.ERROR,
        )
        for ((s, mark) in expected) {
            status = s
            compose.mainClock.advanceTimeBy(FRAME_MS)
            compose.onNodeWithTag(syncMarkTag(mark), useUnmergedTree = true).assertExists()
            MarkState.entries.filter { it != mark }.forEach { compose.onAllNodesWithTag(syncMarkTag(it), useUnmergedTree = true).assertCountEquals(0) }
        }
    }

    @Test
    fun theSettingsCardLeavesARunToTheIndicator() {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        val status = SyncStatus(SyncPhase.RUNNING, done = 9, total = 142, plan = SyncPlan(142, 4_200_000_000L, null))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Column {
                    SyncStatusCard(pairing, status, live = false)
                    SyncIndicator(status, ConnState.OK, onOpen = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(FRAME_MS)
        // The run's state, its count and the turning star: once, in the indicator.
        compose.onAllNodesWithText("Sync in progress", substring = true, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("9 / 142", substring = true, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag(syncMarkTag(MarkState.SYNCING), useUnmergedTree = true).assertCountEquals(1)
        // What only the card has stays: the plan, and Sync now, held while the run lasts.
        compose.onNodeWithTag("sync_plan").assertExists()
        compose.onNodeWithText("Sync now").assertIsNotEnabled()
    }

    /** Settings' card and the indicator as AppShell lays them out, with the
     * card's [live] chosen from the connection as SettingsTab chooses it. */
    private fun settingsWithIndicator(status: SyncStatus, conn: ConnState) {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Column {
                    SyncStatusCard(pairing, status, live = settingsCardIsLive(conn))
                    SyncIndicator(status, conn, onOpen = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(FRAME_MS)
    }

    @Test
    fun withTheServerUnreachableAWaitingSyncStillSaysWhy() {
        settingsWithIndicator(
            SyncStatus(SyncPhase.WAITING, waitingReason = R.string.sync_blocked_needs_unmetered), ConnState.UNREACHABLE,
        )
        compose.onAllNodesWithText("unmetered connection", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun withTheServerUnreachableARunningSyncStillShows() {
        settingsWithIndicator(SyncStatus(SyncPhase.RUNNING, done = 9, total = 142), ConnState.UNREACHABLE)
        compose.onAllNodesWithText("Sync in progress", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun withTheServerAnsweringARunShowsOnce() {
        settingsWithIndicator(SyncStatus(SyncPhase.RUNNING, done = 9, total = 142), ConnState.OK)
        compose.onAllNodesWithText("Sync in progress", substring = true, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("9 / 142", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    /** The real SettingsTab, not a copy of its rule: the tests above call
     * settingsCardIsLive themselves, so they would still pass if SettingsTab
     * stopped calling it. The probe is set by hand, so no request is made. */
    private fun settingsTabWithIndicator(status: SyncStatus, conn: ConnState) {
        val pairing = Prefs.Pairing(serverUrl = "http://127.0.0.1:9", token = "test-token")
        val probe = ServerProbe().apply { state = conn }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Column {
                    SettingsTab(
                        pairing = pairing,
                        treeUri = "content://test/tree",
                        probe = probe,
                        syncStatus = status,
                        nav = rememberNavController(),
                        host = HostActions(onServerUrlChanged = {}, onFolderChanged = {}, onUnpair = {}, onReEnroll = {}),
                    )
                    SyncIndicator(status, conn, onOpen = {})
                }
            }
        }
        repeat(SETTLE_FRAMES) { compose.mainClock.advanceTimeBy(FRAME_MS) }
    }

    @Test
    fun inSettingsWithTheServerUnreachableARunningSyncShowsOnce() {
        settingsTabWithIndicator(SyncStatus(SyncPhase.RUNNING, done = 9, total = 142), ConnState.UNREACHABLE)
        compose.onAllNodesWithText("Can't reach the server", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("Sync in progress", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun inSettingsWithTheServerUnreachableAWaitingSyncSaysWhyOnce() {
        settingsTabWithIndicator(
            SyncStatus(SyncPhase.WAITING, waitingReason = R.string.sync_blocked_needs_unmetered), ConnState.UNREACHABLE,
        )
        compose.onAllNodesWithText("unmetered connection", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    /** The shell's line above the bottom bar on [route], the probe at [conn]. */
    private fun shellLine(route: String, conn: ConnState, status: SyncStatus = SyncStatus(SyncPhase.IDLE)) {
        val probe = ServerProbe().apply { state = conn }
        compose.setContent { MaterialTheme { ShellStatusLine(route, probe, status, onOpenSettings = {}) } }
    }

    @Test
    fun awayFromSettingsTheLineSaysTheServerCannotBeReached() {
        shellLine(Routes.HOME, ConnState.UNREACHABLE)
        compose.onAllNodesWithText("The server cannot be reached", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun onSettingsTheProblemCardAloneSaysIt() {
        shellLine(Routes.SETTINGS, ConnState.UNREACHABLE)
        compose.onAllNodesWithTag("sync_indicator").assertCountEquals(0)
    }

    @Test
    fun onSettingsARefusalIsLeftToItsCardToo() {
        shellLine(Routes.SETTINGS, ConnState.UNAUTHORIZED)
        compose.onAllNodesWithTag("sync_indicator").assertCountEquals(0)
    }

    @Test
    fun onSettingsWithTheServerAnsweringTheLineStillShowsARun() {
        shellLine(Routes.SETTINGS, ConnState.OK, SyncStatus(SyncPhase.RUNNING, done = 9, total = 142))
        compose.onAllNodesWithText("9 / 142", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    private companion object {
        const val SETTLE_FRAMES = 10
        const val FRAME_MS = 32L
        const val FINISH_GONE_MS = 6_000L
    }
}
